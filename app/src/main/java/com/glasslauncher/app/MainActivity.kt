package com.glasslauncher.app

import android.app.AlertDialog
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
import android.graphics.drawable.GradientDrawable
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

        val wp = File(filesDir, "wallpaper.jpg")
        if (wp.exists()) BitmapFactory.decodeFile(wp.path)?.let { glass.setWallpaper(it) }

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

        loadApps()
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
        root.addView(dockBar, FrameLayout.LayoutParams(-1, dpi(76f), Gravity.BOTTOM))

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

        dockRadius = dp(38f)
        val dockBottom = h - insetBottom - dp(20f)
        dockRect.set(dp(24f), dockBottom - dp(76f), w - dp(24f), dockBottom)
        expandedRect.set(dp(12f), insetTop + dp(12f), w - dp(12f), h - insetBottom - dp(12f))
        travel = w * 0.7f

        (dockBar.layoutParams as FrameLayout.LayoutParams).apply {
            setMargins(dpi(24f), 0, dpi(24f), insetBottom + dpi(20f))
        }
        (drawerBox.layoutParams as FrameLayout.LayoutParams).apply {
            setMargins(
                dpi(12f), insetTop + dpi(12f), dpi(12f),
                max(insetBottom, imeBottom) + dpi(12f)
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

        val inv = 1f - progress
        val e = 1f - inv * inv * inv        // borda esquerda do vidro grande vem na frente
        val bE = progress * progress        // borda direita fica para tras -> estica como liquido

        // vidro grande entra pela direita
        val b = RectF(
            expandedRect.left + (1f - e) * w,
            expandedRect.top,
            expandedRect.right + (1f - bE) * w,
            expandedRect.bottom
        )
        val rb = dp(36f)

        // a pagina inicial (dock + relogio) desliza para a esquerda
        val dx = -progress * w * 0.5f
        val fade = smooth(0.45f, 0.9f, progress)
        val a = RectF(dockRect)
        a.offset(dx, 0f)
        val hh = dockRect.height() / 2f * (1f - fade)
        a.top = dockRect.centerY() - hh
        a.bottom = dockRect.centerY() + hh

        if (progress < 0.005f) {
            // vidro grande fora da tela: forma vazia para o shader nao desenhar a area toda
            b.set(a.centerX(), a.centerY(), a.centerX(), a.centerY())
        }
        glass.setShapes(a, dockRadius, b, rb)

        val contentA = ((progress - 0.2f) / 0.5f).coerceIn(0f, 1f)
        drawerBox.alpha = contentA
        drawerBox.translationX = (1f - e) * w
        drawerBox.visibility = if (progress > 0.02f) View.VISIBLE else View.INVISIBLE

        val dockA = (1f - progress * 2.0f).coerceIn(0f, 1f)
        dockBar.alpha = dockA
        dockBar.translationX = dx
        dockBar.visibility = if (dockA <= 0f) View.INVISIBLE else View.VISIBLE

        homeBox.alpha = (1f - progress * 1.8f).coerceIn(0f, 1f)
        homeBox.translationX = dx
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
            val list = AppLoader.load(packageManager, packageName)
            runOnUiThread {
                allApps = list
                applyFilter(search.text.toString())
                initDock()
                rebuildDock()
            }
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

    private fun initDock() {
        val saved = prefs.getString("dock", null)
        dockPkgs.clear()
        if (saved == null) {
            dockPkgs.addAll(defaultDock())
            saveDock()
        } else {
            dockPkgs.addAll(saved.split(",").filter { p -> p.isNotBlank() && allApps.any { it.pkg == p } })
        }
    }

    private fun defaultDock(): List<String> {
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
            if (pkg != null && pkg != "android" && allApps.any { it.pkg == pkg } && pkg !in out) out.add(pkg)
        }
        for (a in allApps) {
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
                setPadding(dpi(10f), dpi(10f), dpi(10f), dpi(10f))
                setOnClickListener { launch(app) }
                setOnLongClickListener { appMenu(app); true }
            }
            dockBar.addView(iv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
    }

    // ------------------------------------------------------------------
    // Menu da home + papel de parede
    // ------------------------------------------------------------------

    private fun homeMenu() {
        AlertDialog.Builder(this)
            .setItems(arrayOf("Trocar papel de parede", "Papel de parede padrao", "Configuracoes")) { _, which ->
                when (which) {
                    0 -> pickImage.launch(arrayOf("image/*"))
                    1 -> {
                        File(filesDir, "wallpaper.jpg").delete()
                        glass.setWallpaper(null)
                    }
                    2 -> startActivity(Intent(Settings.ACTION_SETTINGS))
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
