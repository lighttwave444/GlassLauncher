package com.glasslauncher.app

import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Environment
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.animation.ValueAnimator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

class MainActivity : ComponentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var glass: GlassView
    private lateinit var homeBox: LinearLayout
    private lateinit var dockBar: LinearLayout
    private lateinit var drawerBox: FrameLayout
    private lateinit var search: EditText
    private lateinit var recycler: RecyclerView
    private lateinit var adapter: AppAdapter

    private var allApps: List<AppItem> = emptyList()
    private val dockPkgs = mutableListOf<String>()
    private val prefs by lazy { getSharedPreferences("glass", MODE_PRIVATE) }
    private val io = Executors.newSingleThreadExecutor()

    // 0 = so a home + dock, 1 = gaveta totalmente aberta
    private var progress = 0f
    private var anim: ValueAnimator? = null

    private var insetTop = 0
    private var insetBottom = 0
    private var imeBottom = 0
    private var lastKey = ""
    private var wallpaperLoaded = false
    private var needsPerm = false

    private val dockRect = RectF()
    private val expandedRect = RectF()
    private var dockRadius = 0f
    private var travel = 1f

    // gesto
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var startP = 0f
    private var dragStartX = 0f
    private var vt: VelocityTracker? = null
    private val slop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) setWallpaperFromUri(uri)
    }

    private val wallpaperReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!hasCustomWallpaper()) loadWallpaper(true)
        }
    }

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadApps()
        }
    }

    // ------------------------------------------------------------------
    // Ciclo de vida
    // ------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        buildUi()
        setContentView(root)

        glass.strengthScale = prefs.getFloat("glass_scale3", 1f)
        loadWallpaper(false)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (progress > 0f) animateTo(0f)
            }
        })

        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, f, ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(
            this, wallpaperReceiver, IntentFilter(Intent.ACTION_WALLPAPER_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )

        loadApps()
    }

    override fun onResume() {
        super.onResume()
        // depois de dar a permissao em Configuracoes, carrega o papel de parede do celular
        if (needsPerm && Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
            needsPerm = false
            loadWallpaper(true)
        }
    }

    private fun hasCustomWallpaper() = File(filesDir, "wallpaper.jpg").exists()

    private fun systemWallpaperId(): Int = try {
        WallpaperManager.getInstance(this).getWallpaperId(WallpaperManager.FLAG_SYSTEM)
    } catch (e: Exception) {
        -1
    }

    /**
     * Carrega do cache (rapido) e so le o papel de parede do sistema (lento) quando ele mudou.
     * Tudo fora da thread principal, sem papel de parede provisorio: nao aparece "outro" fundo.
     */
    @Suppress("MissingPermission")
    private fun loadWallpaper(force: Boolean) {
        wallpaperLoaded = true
        io.execute {
            val custom = File(filesDir, "wallpaper.jpg")
            val cache = File(filesDir, "wp_cache.jpg")
            if (custom.exists()) {
                BitmapFactory.decodeFile(custom.path)?.let { b -> runOnUiThread { glass.setWallpaper(b) } }
                return@execute
            }
            val id = systemWallpaperId()
            val cached = if (cache.exists()) BitmapFactory.decodeFile(cache.path) else null
            if (cached != null) runOnUiThread { if (!hasCustomWallpaper()) glass.setWallpaper(cached) }
            val fresh = !force && cached != null && id != -1 && prefs.getInt("wp_id", -2) == id
            if (fresh) return@execute

            var loaded: Bitmap? = null
            var denied = false
            try {
                val d = WallpaperManager.getInstance(this).drawable
                if (d != null) loaded = drawableToBitmap(d)
            } catch (e: SecurityException) {
                denied = true
            } catch (e: Exception) {
            }
            val bmp = loaded
            if (bmp != null) {
                try {
                    cache.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                } catch (e: Exception) {
                }
                prefs.edit().putInt("wp_id", id).apply()
                runOnUiThread { if (!hasCustomWallpaper()) glass.setWallpaper(bmp) }
            } else if (cached == null) {
                needsPerm = denied
                runOnUiThread {
                    if (denied) askAllFilesAccess()
                    glass.showDefaultWallpaper()
                }
            }
        }
    }

    private fun drawableToBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable) {
            val b = d.bitmap
            if (b != null) {
                return if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
            }
        }
        val dm = resources.displayMetrics
        var w = if (d.intrinsicWidth > 0) d.intrinsicWidth else dm.widthPixels
        var h = if (d.intrinsicHeight > 0) d.intrinsicHeight else dm.heightPixels
        val cap = 2600f / max(w, h)
        if (cap < 1f) { w = (w * cap).toInt(); h = (h * cap).toInt() }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        d.setBounds(0, 0, w, h)
        d.draw(c)
        return out
    }

    private fun askAllFilesAccess() {
        if (prefs.getBoolean("asked_files", false)) return
        prefs.edit().putBoolean("asked_files", true).apply()
        AlertDialog.Builder(this)
            .setTitle("Papel de parede do celular")
            .setMessage("Para usar o mesmo papel de parede do celular, permita \"Acesso a todos os arquivos\" para o Glass Launcher.")
            .setPositiveButton("Permitir") { _, _ ->
                try {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                    )
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
            .setNegativeButton("Agora nao", null)
            .show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // botao Home: fecha a gaveta
        if (progress > 0f) {
            anim?.cancel()
            hideKeyboard()
            search.setText("")
            setProgress(0f)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(pkgReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(wallpaperReceiver) } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------
    // Interface (tudo em codigo, sem XML)
    // ------------------------------------------------------------------

    private fun buildUi() {
        glass = GlassView(this)

        root = object : FrameLayout(this@MainActivity) {
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = gestureIntercept(ev)
            override fun onTouchEvent(ev: MotionEvent): Boolean = gestureTouch(ev)
        }
        root.addView(glass, FrameLayout.LayoutParams(-1, -1))

        // Relogio + data
        fun clockStyle(t: TextClock, size: Float, thin: Boolean) {
            t.textSize = size
            t.setTextColor(Color.WHITE)
            t.typeface = Typeface.create(if (thin) "sans-serif-thin" else "sans-serif", Typeface.NORMAL)
            t.setShadowLayer(dp(8f), 0f, dp(2f), 0x66000000)
            t.gravity = Gravity.CENTER
        }
        val clock = TextClock(this).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            clockStyle(this, 78f, true)
        }
        val date = TextClock(this).apply {
            format12Hour = "EEEE, d 'de' MMMM"
            format24Hour = "EEEE, d 'de' MMMM"
            clockStyle(this, 16f, false)
        }
        homeBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(clock, LinearLayout.LayoutParams(-2, -2))
            addView(date, LinearLayout.LayoutParams(-2, -2))
        }
        root.addView(homeBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Dock
        dockBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        root.addView(dockBar, FrameLayout.LayoutParams(-1, dpi(72f), Gravity.BOTTOM))

        // Gaveta
        adapter = AppAdapter(
            onClick = { launch(it) },
            onLong = { appMenu(it) }
        )
        search = EditText(this).apply {
            hint = "Buscar apps"
            setHintTextColor(0x99FFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 15f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dpi(18f), 0, dpi(18f), 0)
            background = GradientDrawable().apply {
                setColor(0x2EFFFFFF)
                cornerRadius = dp(23f)
            }
            doAfterTextChanged { applyFilter(it?.toString().orEmpty()) }
            setOnEditorActionListener { _, _, _ ->
                adapter.items.firstOrNull()?.let { launch(it) }
                true
            }
        }
        recycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 4)   // 4 colunas
            adapter = this@MainActivity.adapter
            clipToPadding = false
            setPadding(dpi(8f), 0, dpi(8f), dpi(8f))
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        drawerBox = FrameLayout(this).apply {
            visibility = View.INVISIBLE
            addView(
                search,
                FrameLayout.LayoutParams(-1, dpi(46f), Gravity.TOP).apply {
                    setMargins(dpi(16f), dpi(18f), dpi(16f), 0)
                }
            )
            addView(
                recycler,
                FrameLayout.LayoutParams(-1, -1).apply { topMargin = dpi(78f) }
            )
        }
        root.addView(drawerBox, FrameLayout.LayoutParams(-1, -1))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            insetTop = bars.top
            insetBottom = bars.bottom
            imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (root.width > 0) relayout(root.width, root.height)
            insets
        }
        root.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            if (r - l > 0 && b - t > 0) root.post { relayout(r - l, b - t) }
        }
    }

    /** Recalcula as formas do vidro e as margens quando tamanho/insets mudam. */
    private fun relayout(w: Int, h: Int) {
        val key = "$w,$h,$insetTop,$insetBottom,$imeBottom"
        if (key == lastKey) return
        lastKey = key

        // geometria medida no Dockwalls (como fracao da tela): margem 5,2%; vidro grande 9,3%..77,6% da altura;
        // dock 85,2%..97% da altura; cantos com raio de 10,1% da largura
        val side = w * 0.052f
        dockRadius = w * 0.101f
        val dockH = h * 0.1183f
        val dockBottom = minOf(h * 0.9703f, h - insetBottom - dp(6f))
        dockRect.set(side, dockBottom - dockH, w - side, dockBottom)
        expandedRect.set(side, max(h * 0.0926f, insetTop + dp(8f)), w - side, minOf(h * 0.776f, dockRect.top - dp(24f)))
        travel = w * 0.7f

        (dockBar.layoutParams as FrameLayout.LayoutParams).apply {
            height = dockRect.height().toInt()
            setMargins(side.toInt(), 0, side.toInt(), (h - dockRect.bottom).toInt())
        }
        (drawerBox.layoutParams as FrameLayout.LayoutParams).apply {
            setMargins(
                side.toInt(), expandedRect.top.toInt(), side.toInt(),
                max((h - expandedRect.bottom).toInt(), imeBottom + dpi(12f))
            )
        }
        (homeBox.layoutParams as FrameLayout.LayoutParams).apply {
            setMargins(0, insetTop + dpi(64f), 0, 0)
        }
        dockBar.requestLayout()
        drawerBox.requestLayout()
        homeBox.requestLayout()
        setProgress(progress)
    }

    // ------------------------------------------------------------------
    // Animacao liquida: dock vira gaveta
    // ------------------------------------------------------------------

    private fun setProgress(p: Float) {
        progress = p.coerceIn(0f, 1f)
        val w = root.width.toFloat()

        // Como no video: o vidro nasce como uma gota na borda direita e cresce ate virar o painel grande.
        // A altura cresce na frente e a largura vem depois, o que da o ar de liquido.
        val inv = 1f - progress
        val easeH = 1f - inv * inv * inv          // sobe rapido
        val easeW = smooth(0f, 1f, progress)      // abre devagar
        val r0 = dp(48f)
        val cx = lerp(w - dp(8f), expandedRect.centerX(), easeW)
        val cy = expandedRect.centerY()
        val hw = lerp(r0, expandedRect.width() / 2f, easeW)
        val hh = lerp(r0, expandedRect.height() / 2f, easeH)
        val b = RectF(cx - hw, cy - hh, cx + hw, cy + hh)
        val rb = lerp(r0, w * 0.101f, easeW)
        if (progress < 0.005f) {
            // sem vidro grande: forma vazia para o shader nao desenhar a area toda
            b.set(dockRect.centerX(), dockRect.centerY(), dockRect.centerX(), dockRect.centerY())
        }
        glass.setShapes(dockRect, dockRadius, b, rb)

        // fundo fora do vidro desfoca enquanto a gota existe e volta a ficar nitido ao abrir
        glass.blurAmount = smooth(0f, 0.12f, progress) * (1f - smooth(0.35f, 0.95f, progress))

        val contentA = ((progress - 0.55f) / 0.45f).coerceIn(0f, 1f)
        drawerBox.alpha = contentA
        drawerBox.scaleX = lerp(0.92f, 1f, contentA)
        drawerBox.scaleY = lerp(0.92f, 1f, contentA)
        drawerBox.visibility = if (progress > 0.3f) View.VISIBLE else View.INVISIBLE

        // so o relogio sai de cena
        homeBox.alpha = (1f - progress * 1.8f).coerceIn(0f, 1f)
        homeBox.translationX = -progress * w * 0.4f
    }

    /** Camada de hardware durante a animacao: a gaveta vira uma textura so, sem redesenhar os icones a cada quadro. */
    private fun setLayers(on: Boolean) {
        val t = if (on) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        drawerBox.setLayerType(t, null)
        dockBar.setLayerType(t, null)
        homeBox.setLayerType(t, null)
    }

    private fun animateTo(target: Float) {
        anim?.cancel()
        if (target == 0f) {
            hideKeyboard()
            search.setText("")
        }
        setLayers(true)
        anim = ValueAnimator.ofFloat(progress, target).apply {
            duration = 280
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { setProgress(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { setLayers(false) }
                override fun onAnimationCancel(a: android.animation.Animator) { setLayers(false) }
            })
            start()
        }
    }

    // ------------------------------------------------------------------
    // Gestos: deslizar para cima abre, para baixo fecha
    // ------------------------------------------------------------------

    private val detector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                if (progress < 0.01f) homeMenu()
            }
        })
    }

    /** Decide se o movimento atual vira um arrasto vertical da gaveta. */
    private fun maybeStartDrag(ev: MotionEvent) {
        if (dragging) return
        val dy = ev.y - downY
        val dx = ev.x - downX
        if (abs(dx) <= slop || abs(dx) <= abs(dy)) return
        // puxar para a esquerda abre o vidro grande; para a direita fecha
        if (progress < 0.01f && dx < 0) {
            dragging = true
        } else if (progress > 0.01f && dx > 0) {
            dragging = true
        }
        if (dragging) {
            anim?.cancel()
            setLayers(true)
            startP = progress
            dragStartX = ev.x
        }
    }

    private fun gestureIntercept(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                dragging = false
                vt?.recycle()
                vt = VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(ev)
                maybeStartDrag(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) {
                    vt?.recycle()
                    vt = null
                }
            }
        }
        return dragging
    }

    private fun gestureTouch(ev: MotionEvent): Boolean {
        detector.onTouchEvent(ev)
        // Quando nenhum filho pega o toque, o intercept nao e chamado: iniciamos o arrasto aqui.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = ev.x
            downY = ev.y
            dragging = false
            if (vt == null) vt = VelocityTracker.obtain().also { it.addMovement(ev) }
        } else {
            vt?.addMovement(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                maybeStartDrag(ev)
                if (dragging) setProgress(startP + (dragStartX - ev.x) / travel)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.xVelocity ?: 0f
                    val target = when {
                        vy < -900f -> 1f
                        vy > 900f -> 0f
                        progress > 0.5f -> 1f
                        else -> 0f
                    }
                    dragging = false
                    animateTo(target)
                } else if (ev.actionMasked == MotionEvent.ACTION_UP && progress > 0.5f) {
                    // toque fora da gaveta fecha
                    val outside = ev.x < expandedRect.left || ev.x > expandedRect.right ||
                        ev.y < expandedRect.top || ev.y > expandedRect.bottom
                    if (outside) animateTo(0f)
                }
                vt?.recycle()
                vt = null
            }
        }
        return true
    }

    // ------------------------------------------------------------------
    // Apps
    // ------------------------------------------------------------------

    private fun loadApps() {
        io.execute {
            val pm = packageManager
            val list = AppLoader.load(pm, packageName)          // rapido, sem icones
            val dock = resolveDock(list)
            runOnUiThread {
                allApps = list
                dockPkgs.clear()
                dockPkgs.addAll(dock)
                applyFilter(search.text.toString())
            }
            // 1) icones do dock primeiro  2) depois a gaveta
            list.filter { it.pkg in dock }.forEach { AppLoader.loadIcon(pm, it) }
            runOnUiThread { rebuildDock() }
            var n = 0
            for (a in list) {
                if (a.icon == null) AppLoader.loadIcon(pm, a)
                if (++n == 28) runOnUiThread { adapter.notifyDataSetChanged() }
            }
            runOnUiThread { adapter.notifyDataSetChanged() }
        }
    }

    private fun applyFilter(q: String) {
        adapter.submit(
            if (q.isBlank()) allApps else allApps.filter { it.label.contains(q, ignoreCase = true) }
        )
    }

    private fun launch(app: AppItem) {
        val i = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app.pkg, app.activity))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(this, "Nao consegui abrir ${app.label}", Toast.LENGTH_SHORT).show()
            return
        }
        if (progress > 0f) {
            hideKeyboard()
            root.postDelayed({
                anim?.cancel()
                search.setText("")
                setProgress(0f)
            }, 250)
        }
    }

    private fun appMenu(app: AppItem) {
        val inDock = dockPkgs.contains(app.pkg)
        val items = arrayOf(
            if (inDock) "Remover do dock" else "Adicionar ao dock",
            "Informacoes do app",
            "Desinstalar"
        )
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        if (inDock) {
                            dockPkgs.remove(app.pkg)
                        } else if (dockPkgs.size >= 5) {
                            Toast.makeText(this, "Dock cheia (maximo 5)", Toast.LENGTH_SHORT).show()
                            return@setItems
                        } else {
                            dockPkgs.add(app.pkg)
                        }
                        saveDock()
                        rebuildDock()
                    }
                    1 -> startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}"))
                    )
                    2 -> startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
                }
            }
            .show()
    }

    // ------------------------------------------------------------------
    // Dock
    // ------------------------------------------------------------------

    private fun resolveDock(list: List<AppItem>): List<String> {
        val saved = prefs.getString("dock", null)
        if (saved == null) {
            val d = defaultDock(list)
            prefs.edit().putString("dock", d.joinToString(",")).apply()
            return d
        }
        return saved.split(",").filter { p -> p.isNotBlank() && list.any { it.pkg == p } }
    }

    private fun defaultDock(list: List<AppItem>): List<String> {
        val probes = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://")),
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        )
        val out = mutableListOf<String>()
        for (p in probes) {
            val pkg = packageManager.resolveActivity(p, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
            if (pkg != null && pkg != "android" && list.any { it.pkg == pkg } && pkg !in out) out.add(pkg)
        }
        for (a in list) {
            if (out.size >= 4) break
            if (a.pkg !in out) out.add(a.pkg)
        }
        return out
    }

    private fun saveDock() {
        prefs.edit().putString("dock", dockPkgs.joinToString(",")).apply()
    }

    private fun rebuildDock() {
        dockBar.removeAllViews()
        for (pkg in dockPkgs) {
            val app = allApps.firstOrNull { it.pkg == pkg } ?: continue
            val iv = ImageView(this).apply {
                setImageDrawable(app.newIcon())
                scaleType = ImageView.ScaleType.FIT_CENTER
                setOnClickListener { launch(app) }
                setOnLongClickListener { appMenu(app); true }
            }
            val slot = FrameLayout(this)
            slot.addView(iv, FrameLayout.LayoutParams(dpi(64f), dpi(64f), Gravity.CENTER))
            dockBar.addView(slot, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
    }

    // ------------------------------------------------------------------
    // Menu da home + papel de parede
    // ------------------------------------------------------------------

    private fun homeMenu() {
        val build = try {
            packageManager.getPackageInfo(packageName, 0).versionCode
        } catch (e: Exception) { 0 }
        AlertDialog.Builder(this)
            .setTitle("Glass Launcher - build $build")
            .setItems(
                arrayOf(
                    "Trocar papel de parede", "Usar papel de parede do celular", "Configuracoes",
                    "Vidro: suave", "Vidro: igual ao Dockwalls", "Vidro: forte"
                )
            ) { _, which ->
                when (which) {
                    0 -> pickImage.launch(arrayOf("image/*"))
                    1 -> {
                        File(filesDir, "wallpaper.jpg").delete()
                        prefs.edit().putBoolean("asked_files", false).apply()
                        loadWallpaper(true)
                    }
                    2 -> startActivity(Intent(Settings.ACTION_SETTINGS))
                    3, 4, 5 -> {
                        val v = when (which) { 3 -> 0.6f; 4 -> 1f; else -> 1.35f }
                        glass.strengthScale = v
                        prefs.edit().putFloat("glass_scale3", v).apply()
                    }
                }
            }
            .show()
    }

    private fun setWallpaperFromUri(uri: Uri) {
        io.execute {
            try {
                val dm = resources.displayMetrics
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                var s = 1
                while (o.outWidth / (s * 2) >= dm.widthPixels && o.outHeight / (s * 2) >= dm.heightPixels) s *= 2
                val o2 = BitmapFactory.Options().apply { inSampleSize = s }
                val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
                    ?: throw IllegalStateException("sem imagem")
                File(filesDir, "wallpaper.jpg").outputStream().use {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, it)
                }
                runOnUiThread { glass.setWallpaper(bmp) }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Nao consegui usar essa imagem", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(root.windowToken, 0)
        search.clearFocus()
    }
}
