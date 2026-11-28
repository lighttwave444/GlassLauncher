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
    private val bevel = context.dp(22f)      // largura da faixa de refracao nas bordas
    private val strength = context.dp(18f)   // quanto a borda "entorta" o fundo
    private val goo = context.dp(34f)        // quao liquida e a fusao entre as formas
    // -----------------------------------------------------------

    private var source: Bitmap? = null
    private var sharp: Bitmap? = null
    private var blur: Bitmap? = null
    private var agsl: AgslGlass? = null

    private val shapeA = RectF()
    private val shapeB = RectF()
    private var radA = 0f
    private var radB = 0f

    private val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fbFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x30FFFFFF }
    private val fbStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1.2f)
        color = 0x90FFFFFF.toInt()
    }
    private val fbPath = Path()

    fun setWallpaper(bmp: Bitmap?) {
        source = bmp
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
        val src = source ?: defaultWallpaper(width, height)
        val s = centerCrop(src, width, height)
        val b = blurred(s)
        sharp = s
        blur = b
        agsl = null
        if (Build.VERSION.SDK_INT >= 33) {
            agsl = try {
                AgslGlass(s, b)
            } catch (t: Throwable) {
                Log.e("GlassView", "AGSL falhou, usando fallback", t)
                null
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val s = sharp ?: return
        canvas.drawBitmap(s, 0f, 0f, bgPaint)

        val bounds = RectF(shapeA)
        bounds.union(shapeB)
        val pad = goo + context.dp(6f)
        bounds.inset(-pad, -pad)
        if (!bounds.intersect(0f, 0f, width.toFloat(), height.toFloat())) return

        val ag = agsl
        if (Build.VERSION.SDK_INT >= 33 && ag != null) {
            ag.draw(canvas, shapeA, radA, shapeB, radB, bounds, goo, bevel, strength)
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
        blur?.let { canvas.drawBitmap(it, 0f, 0f, bgPaint) }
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

    /** Desfoque barato: reduz aos poucos e amplia com filtro bilinear. */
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
    private class AgslGlass(sharp: Bitmap, blur: Bitmap) {
        private val shader = RuntimeShader(SRC)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            shader.setInputShader(
                "sharp", BitmapShader(sharp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            )
            shader.setInputShader(
                "blurred", BitmapShader(blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            )
            paint.shader = shader
        }

        fun draw(
            c: Canvas, a: RectF, ra: Float, b: RectF, rb: Float, bounds: RectF,
            goo: Float, bevel: Float, strength: Float
        ) {
            shader.setFloatUniform("rectA", a.centerX(), a.centerY(), a.width() / 2f, a.height() / 2f)
            shader.setFloatUniform("rectB", b.centerX(), b.centerY(), b.width() / 2f, b.height() / 2f)
            shader.setFloatUniform("radii", ra, rb)
            shader.setFloatUniform("goo", max(goo, 1f))
            shader.setFloatUniform("bevel", max(bevel, 1f))
            shader.setFloatUniform("strength", strength)
            c.drawRect(bounds, paint)
        }

        companion object {
            const val SRC = """
uniform shader sharp;
uniform shader blurred;
uniform float4 rectA;
uniform float4 rectB;
uniform float2 radii;
uniform float goo;
uniform float bevel;
uniform float strength;

float sdBox(float2 p, float2 c, float2 h, float r) {
    float2 q = abs(p - c) - h + float2(r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float sdScene(float2 p) {
    float a = sdBox(p, rectA.xy, rectA.zw, radii.x);
    float b = sdBox(p, rectB.xy, rectB.zw, radii.y);
    float h = max(goo - abs(a - b), 0.0) / goo;
    return min(a, b) - h * h * goo * 0.25;
}

half4 main(float2 p) {
    float d = sdScene(p);

    // sombra suave fora do vidro
    if (d > 0.5) {
        float s = 1.0 - clamp(d / 30.0, 0.0, 1.0);
        return half4(0.0, 0.0, 0.0, half(0.20 * s * s));
    }
    float cover = clamp(0.5 - d, 0.0, 1.0);
    float depth = max(-d, 0.0);

    // Miolo do vidro (longe da borda): so desfoque + veu branco neutro. Barato.
    if (depth > bevel) {
        float3 c = blurred.eval(p).rgb;
        float l = dot(c, float3(0.299, 0.587, 0.114));
        c = mix(float3(l), c, 1.10);
        c = c * 0.88 + float3(0.09);
        return half4(half3(c * cover), half(cover));
    }

    // Borda: normal por diferenca para frente (3 avaliacoes em vez de 5)
    float e = 1.5;
    float2 g = float2(sdScene(p + float2(e, 0.0)) - d, sdScene(p + float2(0.0, e)) - d);
    float2 n = g / max(length(g), 0.0001);

    float t = 1.0 - clamp(depth / bevel, 0.0, 1.0);
    float lens = t * t;

    // refracao: perto da borda o fundo e "puxado" para fora
    float2 sp = p + n * lens * strength;
    float3 col = mix(blurred.eval(sp).rgb, sharp.eval(sp).rgb, 0.45 * t);

    float lum = dot(col, float3(0.299, 0.587, 0.114));
    col = mix(float3(lum), col, 1.10);
    col = col * 0.88 + float3(0.09);

    // luz vinda do canto superior esquerdo
    float2 L = normalize(float2(-0.55, -0.83));
    float facing = dot(n, L);
    float hi = pow(max(facing, 0.0), 2.0);
    float lo = pow(max(-facing, 0.0), 2.0);
    float rim = 1.0 - clamp(depth / 2.2, 0.0, 1.0);
    col += float3(1.0) * (rim * (0.30 + 0.70 * hi + 0.25 * lo) + lens * (0.10 * hi + 0.05 * lo));

    col = clamp(col, float3(0.0), float3(1.0));
    return half4(half3(col * cover), half(cover));
}
"""
        }
    }
}
