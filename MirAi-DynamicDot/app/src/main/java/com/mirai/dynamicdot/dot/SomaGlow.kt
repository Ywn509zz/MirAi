package com.mirai.dynamicdot.dot

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RuntimeShader
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Lueur Sōma : un dégradé pastel (violet, rose, orange, bleu) qui tourne le long
 * des bords de l'écran, d'après Animation_MirAi.mp4. Fenêtre plein écran
 * transparente aux touches, posée par SystemUI.
 */
class SomaGlow(private val ctx: Context, private val wm: WindowManager, private val windowType: Int) {

    private var view: GlowView? = null
    private var fade: ValueAnimator? = null

    fun show() {
        fade?.cancel()
        val v = view ?: GlowView(ctx).also { gv ->
            // Fenêtre refusée : on le note et on s'arrête (une exception ici ferait planter SystemUI,
            // et une vue gardée sans fenêtre empêcherait la lueur de jamais revenir)
            try { wm.addView(gv, overlayParams(windowType, "MirAiSomaGlow")) }
            catch (t: Throwable) { log("lueur Sōma : fenêtre refusée ($t)"); return }
            view = gv
        }
        fade = ValueAnimator.ofFloat(v.level, 1f).apply {
            duration = 600
            addUpdateListener { v.level = it.animatedValue as Float }
            start()
        }
    }

    fun hide() {
        val v = view ?: return
        fade?.cancel()
        fade = ValueAnimator.ofFloat(v.level, 0f).apply {
            duration = 450
            addUpdateListener { v.level = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (v.level <= 0.01f) { try { wm.removeView(v) } catch (_: Throwable) {}; if (view === v) view = null }
                }
            })
            start()
        }
    }

    private class GlowView(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val shader: RuntimeShader? = try { RuntimeShader(AGSL) } catch (t: Throwable) { log("lueur Sōma refusée : $t"); null }
        private val paint = Paint().apply { shader = this@GlowView.shader }
        private val start = SystemClock.uptimeMillis()
        private val radius = run {
            val id = resources.getIdentifier("rounded_corner_radius", "dimen", "android")
            if (id > 0) resources.getDimensionPixelSize(id).toFloat() else 40f * d
        }
        var level = 0f
            set(v) { field = v; invalidate() }

        override fun onDraw(c: Canvas) {
            // Rendu logiciel (certains appareils, captures) : pas de shader possible, on ne dessine rien
            if (!c.isHardwareAccelerated) return
            val sh = shader ?: return
            sh.setFloatUniform("size", width.toFloat(), height.toFloat())
            sh.setFloatUniform("radius", radius)
            sh.setFloatUniform("glow", 22f * d)
            sh.setFloatUniform("time", (SystemClock.uptimeMillis() - start) / 1000f / animScale())
            sh.setFloatUniform("level", level)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            if (level > 0.01f) postInvalidateOnAnimation()
        }

        companion object {
            const val AGSL = """
                uniform float2 size;
                uniform float  radius;
                uniform float  glow;
                uniform float  time;
                uniform float  level;

                float sdBox(float2 p, float2 b, float r) {
                    float2 q = abs(p) - b + r;
                    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
                }
                // Palette pastel de la vidéo : violet, rose, orange, bleu
                float3 palette(float x) {
                    float3 c0 = float3(0.78, 0.49, 1.00);
                    float3 c1 = float3(1.00, 0.55, 0.80);
                    float3 c2 = float3(1.00, 0.80, 0.52);
                    float3 c3 = float3(0.50, 0.78, 1.00);
                    x = fract(x) * 4.0;
                    if (x < 1.0) return mix(c0, c1, smoothstep(0.0, 1.0, x));
                    if (x < 2.0) return mix(c1, c2, smoothstep(1.0, 2.0, x));
                    if (x < 3.0) return mix(c2, c3, smoothstep(2.0, 3.0, x));
                    return mix(c3, c0, smoothstep(3.0, 4.0, x));
                }
                half4 main(float2 p) {
                    float2 c = size * 0.5;
                    float d = -sdBox(p - c, c, radius);        // distance au bord, vers l'intérieur
                    if (d < 0.0) return half4(0.0);
                    // plus loin que 5,81 lueurs du bord, g < exp(-5,81) < 0,003 quels que soient wobble (au plus 1)
                    // et level (au plus 1) : pixel vide de toute façon, on évite atan, sin et exp
                    if (d > glow * 5.81) return half4(0.0);
                    // la lueur respire un peu et s'élargit par endroits
                    float ang = atan(p.y - c.y, p.x - c.x) / 6.2831853;
                    float wobble = 0.75 + 0.25 * sin(ang * 12.566 + time * 1.7);
                    float g = exp(-d / (glow * wobble)) * level;
                    if (g < 0.003) return half4(0.0);
                    float3 col = palette(ang + time * 0.12);
                    float a = clamp(g * 1.15, 0.0, 1.0);
                    return half4(half3(col * a), half(a));
                }
            """
        }
    }
}

/**
 * Fenêtre plein écran transparente aux touches et sans focus, posée par SystemUI par-dessus tout
 * (lueur Sōma, ouverture et fermeture d'app depuis le Dot), sous l'encoche comprise.
 */
fun overlayParams(type: Int, title: String) = WindowManager.LayoutParams(
    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
    PixelFormat.TRANSLUCENT
).apply {
    gravity = Gravity.TOP or Gravity.START
    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    fitInsetsTypes = 0
    this.title = title
    forceHardware(this)
}

/**
 * SystemUI tourne parfois sans accélération graphique (appareils modestes) ; ce drapeau
 * privé la force pour nos fenêtres, sans quoi les shaders sont impossibles.
 */
fun forceHardware(lp: WindowManager.LayoutParams) {
    try {
        val f = WindowManager.LayoutParams::class.java.getField("privateFlags")
        f.setInt(lp, f.getInt(lp) or 0x2) // PRIVATE_FLAG_FORCE_HARDWARE_ACCELERATED
    } catch (t: Throwable) {
        log("accélération forcée impossible : $t")
    }
}
