package com.glasslauncher.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import android.view.View
import androidx.annotation.RequiresApi
import java.util.Random
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Desenha o papel de parede e, por cima, o "vidro liquido":
 * duas formas (dock + gaveta) fundidas por uma uniao suave (metaball),
 * com refracao nas bordas, brilho e sombra.
 *
 * Android 13+ (AGSL): shader de verdade. Antes disso: vidro simples (fallback).
 */
class GlassView(context: Context) : View(context) {

    // ---- AJUSTES DO VIDRO (mexa aqui para mudar o visual) ----
    private val bevel = context.dp(44f)      // largura MAXIMA da lente nas bordas (vidro fino usa menos)
    private val strength = context.dp(6f)    // forca da lente (multiplicada pelo nivel escolhido no menu)
    private val rimW = context.dp(2f)        // espessura do contorno do vidro
    private val goo = context.dp(7f)         // fusao entre as formas (pequena: os dois vidros ficam separados)
    // -----------------------------------------------------------

    /** 0.5 = suave, 1 = medio, 1.7 = igual ao video de referencia */
    var strengthScale = 1f
        set(v) {
            field = v
            invalidate()
        }

    /** 0..1: quanto o fundo FORA do vidro fica desfocado (so durante a animacao, como no video). */
    var blurAmount = 0f
        set(v) {
            if (v != field) {
                field = v
                invalidate()
            }
        }

    private var blurBmp: Bitmap? = null
    private val blurPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val blurExec = Executors.newSingleThreadExecutor()
    private var buildGen = 0

    private var source: Bitmap? = null
    private var sharp: Bitmap? = null
    private var agsl: AgslGlass? = null

    private val shapeA = RectF()
    private val shapeB = RectF()
    private var radA = 0f
    private var radB = 0f

    private val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fbFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FFFFFF }
    private val fbStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1.2f)
        color = 0x90FFFFFF.toInt()
    }
    private val fbPath = Path()

    private var defaultPending = false

    fun setWallpaper(bmp: Bitmap?) {
        source = bmp
        if (bmp != null) defaultPending = false
        rebuild()
    }

    /** So usado se nao der para ler o papel de parede do celular. */
    fun showDefaultWallpaper() {
        defaultPending = true
        rebuild()
    }

    fun setShapes(a: RectF, ra: Float, b: RectF, rb: Float) {
        shapeA.set(a)
        shapeB.set(b)
        radA = min(ra, min(a.width(), a.height()) / 2f)
        radB = min(rb, min(b.width(), b.height()) / 2f)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    private fun rebuild() {
        if (width <= 0 || height <= 0) return
        val src = source ?: (if (defaultPending) defaultWallpaper(width, height) else null)
        if (src == null) {
            // sem imagem ainda: nao desenha nada (o papel de parede do sistema aparece por tras)
            sharp = null
            agsl = null
            invalidate()
            return
        }
        val soft = centerCrop(src, width, height)
        val s = try {
            soft.copy(Bitmap.Config.HARDWARE, false)?.also { soft.recycle() } ?: soft
        } catch (t: Throwable) {
            soft
        }
        sharp = s
        blurBmp = null
        val gen = ++buildGen
        val w = width
        val h = height
        blurExec.execute {
            try {
                val bl = blurred(centerCrop(src, w, h))
                val hw = try { bl.copy(Bitmap.Config.HARDWARE, false)?.also { bl.recycle() } ?: bl } catch (t: Throwable) { bl }
                post {
                    if (gen == buildGen) {
                        blurBmp = hw
                        invalidate()
                    }
                }
            } catch (t: Throwable) {
            }
        }
        agsl = null
        if (Build.VERSION.SDK_INT >= 33) {
            agsl = try {
                AgslGlass(s)
            } catch (t: Throwable) {
                Log.e("GlassView", "AGSL falhou, usando fallback", t)
                post {
                    android.widget.Toast.makeText(
                        context, "Vidro simples (shader falhou): " + t.message, android.widget.Toast.LENGTH_LONG
                    ).show()
                }
                null
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        sharp?.let { canvas.drawBitmap(it, 0f, 0f, bgPaint) }
        val bb = blurBmp
        if (blurAmount > 0.01f && bb != null) {
            blurPaint.alpha = (blurAmount.coerceIn(0f, 1f) * 255f).toInt()
            canvas.drawBitmap(bb, 0f, 0f, blurPaint)
        }

        val bounds = RectF(shapeA)
        bounds.union(shapeB)
        val pad = goo + context.dp(6f)
        bounds.inset(-pad, -pad)
        if (!bounds.intersect(0f, 0f, width.toFloat(), height.toFloat())) return

        val ag = agsl
        if (Build.VERSION.SDK_INT >= 33 && ag != null) {
            try {
                ag.draw(canvas, shapeA, radA, shapeB, radB, bounds, goo, bevel, strength * strengthScale, rimW)
            } catch (t: Throwable) {
                agsl = null
                post {
                    android.widget.Toast.makeText(
                        context, "Vidro simples (erro ao desenhar): " + t.message, android.widget.Toast.LENGTH_LONG
                    ).show()
                    invalidate()
                }
            }
        } else {
            drawFallback(canvas)
        }
    }

    private fun drawFallback(canvas: Canvas) {
        fbPath.reset()
        fbPath.addRoundRect(shapeA, radA, radA, Path.Direction.CW)
        fbPath.addRoundRect(shapeB, radB, radB, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(fbPath)
        canvas.drawPath(fbPath, fbFill)
        canvas.restore()
        canvas.drawRoundRect(shapeA, radA, radA, fbStroke)
        canvas.drawRoundRect(shapeB, radB, radB, fbStroke)
    }

    // ------------------------------------------------------------------
    // Bitmaps
    // ------------------------------------------------------------------

    private fun centerCrop(src: Bitmap, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val scale = max(w / src.width.toFloat(), h / src.height.toFloat())
        val m = Matrix()
        m.postScale(scale, scale)
        m.postTranslate((w - src.width * scale) / 2f, (h - src.height * scale) / 2f)
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** Desfoque barato: reduz aos poucos e amplia com filtro bilinear (roda fora da thread principal). */
    private fun blurred(src: Bitmap): Bitmap {
        val tw = max(1, src.width / 14)
        var cur = src
        while (cur.width / 2 >= tw) {
            cur = Bitmap.createScaledBitmap(cur, cur.width / 2, cur.height / 2, true)
        }
        val mid = Bitmap.createScaledBitmap(cur, max(1, cur.width * 2), max(1, cur.height * 2), true)
        return Bitmap.createScaledBitmap(mid, src.width, src.height, true)
    }

    /** Papel de parede padrao: gradiente + manchas de cor + estrelinhas. */
    private fun defaultWallpaper(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            0xFF0B1030.toInt(), 0xFF3A0F57.toInt(), Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)

        fun blob(cx: Float, cy: Float, r: Float, color: Int) {
            p.shader = RadialGradient(
                cx * w, cy * h, r * w, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
        blob(0.15f, 0.18f, 0.75f, 0xCC22D3EE.toInt())
        blob(0.90f, 0.32f, 0.70f, 0xCCEC4899.toInt())
        blob(0.25f, 0.65f, 0.65f, 0xCCF97316.toInt())
        blob(0.85f, 0.88f, 0.70f, 0xCC3B82F6.toInt())

        p.shader = null
        val rnd = Random(7)
        repeat(140) {
            p.color = ((40 + rnd.nextInt(120)) shl 24) or 0x00FFFFFF
            c.drawCircle(
                rnd.nextFloat() * w, rnd.nextFloat() * h,
                context.dp(0.6f + rnd.nextFloat() * 1.4f), p
            )
        }
        return bmp
    }

    // ------------------------------------------------------------------
    // Shader AGSL (Android 13+)
    // ------------------------------------------------------------------

    @RequiresApi(33)
    private class AgslGlass(sharp: Bitmap) {
        private val shader = RuntimeShader(SRC)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            shader.setInputShader(
                "sharp", BitmapShader(sharp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            )
            paint.shader = shader
        }

        fun draw(
            c: Canvas, a: RectF, ra: Float, b: RectF, rb: Float, bounds: RectF,
            goo: Float, bevel: Float, strength: Float, rimW: Float
        ) {
            shader.setFloatUniform("rectA", a.centerX(), a.centerY(), a.width() / 2f, a.height() / 2f)
            shader.setFloatUniform("rectB", b.centerX(), b.centerY(), b.width() / 2f, b.height() / 2f)
            shader.setFloatUniform("radii", ra, rb)
            shader.setFloatUniform("goo", max(goo, 1f))
            shader.setFloatUniform("bevel", max(bevel, 1f))
            shader.setFloatUniform("strength", strength)
            shader.setFloatUniform("rimW", max(rimW, 1f))
            c.drawRect(bounds, paint)
        }

        companion object {
            const val SRC = """
uniform shader sharp;
uniform float4 rectA;
uniform float4 rectB;
uniform float2 radii;
uniform float goo;
uniform float bevel;
uniform float strength;
uniform float rimW;

float sdBox(float2 p, float2 c, float2 h, float r) {
    float2 q = abs(p - c) - h + float2(r);
    // canto em arco circular (igual ao do video de referencia)
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float sdScene(float2 p) {
    float a = sdBox(p, rectA.xy, rectA.zw, radii.x);
    float b = sdBox(p, rectB.xy, rectB.zw, radii.y);
    float h = max(goo - abs(a - b), 0.0) / goo;
    return min(a, b) - h * h * goo * 0.25;
}

half4 main(float2 p) {
    float a = sdBox(p, rectA.xy, rectA.zw, radii.x);
    float b = sdBox(p, rectB.xy, rectB.zw, radii.y);
    float hh = max(goo - abs(a - b), 0.0) / goo;
    float d = min(a, b) - hh * hh * goo * 0.25;

    // sombra suave embaixo do vidro (da profundidade)
    if (d > 0.5) {
        float s = 1.0 - clamp(d / 28.0, 0.0, 1.0);
        return half4(0.0, 0.0, 0.0, half(0.22 * s * s));
    }
    float cover = clamp(0.5 - d, 0.0, 1.0);
    float depth = max(-d, 0.0);

    // Lente "cupula": vidro fino (dock) entorta quase todo; vidro grande so perto da borda
    float R = (a < b) ? min(rectA.z, rectA.w) : min(rectB.z, rectB.w);
    float band = max(min(R * 0.9, bevel), 1.0);
    float inner = band * 1.3;

    // Miolo: vidro limpo, so a imagem de fundo
    if (depth > inner) {
        float3 c = sharp.eval(p).rgb + float3(0.025);
        return half4(half3(c * cover), half(cover));
    }

    // normal da borda (gradiente do campo de distancia)
    float e = 1.5;
    float2 g = float2(sdScene(p + float2(e, 0.0)) - d, sdScene(p + float2(0.0, e)) - d);
    float2 n = g / max(length(g), 0.0001);

    // lente de cupula: o desvio e forte na beirada e vai caindo ate o centro
    float u = clamp(depth / band, 0.0, 1.0);
    float v = 1.0 - u;
    float slope = min(v / sqrt(max(1.0 - v * v, 0.02)), 2.5);
    float lens = (u < 1.0) ? slope : 0.0;

    float3 col;
    if (lens > 0.001) {
        // refracao: o fundo de dentro e puxado para a borda, com leve dispersao de cor
        float2 off = -n * lens * strength;
        col = float3(
            sharp.eval(p + off * 0.97).r,
            sharp.eval(p + off).g,
            sharp.eval(p + off * 1.03).b
        );
    } else {
        col = sharp.eval(p).rgb;
    }
    col += float3(0.025);

    // luz vinda do canto superior esquerdo
    float2 L = normalize(float2(-0.55, -0.83));
    float facing = dot(n, L);
    float hi = pow(max(facing, 0.0), 2.0);
    float lo = pow(max(-facing, 0.0), 2.0);

    // espessura do vidro: borda levemente escura + brilho suave perto da luz
    float glow = 1.0 - clamp(depth / inner, 0.0, 1.0);
    glow = glow * glow;
    col *= 1.0 - 0.25 * glow;
    col += float3(1.0) * glow * (0.16 * hi + 0.06 * lo);

    // linha escura fina logo dentro do contorno + contorno branco brilhante
    float dk = smoothstep(0.0, rimW * 0.5, depth) * (1.0 - smoothstep(rimW * 0.5, rimW * 3.0, depth));
    col *= 1.0 - 0.40 * dk;
    float rim = 1.0 - clamp(depth / rimW, 0.0, 1.0);
    col += float3(1.0) * rim * (0.35 + 0.75 * hi + 0.45 * lo);

    col = clamp(col, float3(0.0), float3(1.0));
    return half4(half3(col * cover), half(cover));
}
"""
        }
    }
}
