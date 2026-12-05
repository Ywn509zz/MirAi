package com.mirai.dynamicdot.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import com.mirai.dynamicdot.dot.log
import kotlin.math.min

/**
 * Dessine la pilule en verre liquide : capture du fond → flou → lentille AGSL
 * (réfraction, dispersion, reflets). Même chaîne que GlassLensRenderer de
 * Liquid-Glass-Android, mais alimentée par une capture d'écran.
 */
class GlassRenderer(private val density: Float) {

    private val node = RenderNode("MiraiDotGlass")
    private var shader: RuntimeShader? = null
    var broken = false
        private set

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private var shaderBitmap: Bitmap? = null
    private var lastKey: String? = null

    /**
     * @param area zone dessinée (pilule + bulle éventuelle), en coordonnées de la vue
     * @param pill rectangle de la pilule ; [sec] bulle secondaire fondue avec elle (largeur [k])
     * @param viewOnScreen position de la vue à l'écran
     * @param backdrop capture (réduite) de [backdropRect], en coordonnées écran
     */
    fun draw(
        canvas: Canvas, area: RectF, pill: RectF, radius: Float, sec: RectF?, secR: Float, k: Float,
        viewOnScreen: IntArray, backdrop: Bitmap, backdropRect: Rect, s: GlassSettings,
        /** Rayons par coin (haut-gauche, haut-droit, bas-droit, bas-gauche) ; sinon [radius] partout. */
        radii: FloatArray? = null,
    ): Boolean {
        if (broken || !canvas.isHardwareAccelerated) return false
        val w = area.width(); val h = area.height()
        if (w < 2f || h < 2f || pill.height() < 2f) return false
        val sh = shader ?: try {
            RuntimeShader(LensShader.AGSL).also { shader = it }
        } catch (t: Throwable) {
            broken = true; log("verre liquide : shader AGSL refusé ($t)"); return false
        }

        val blur = s.blur * density
        val margin = (blur * 2f).toInt() + 2
        val ph = pill.height()
        val r = min(radius, ph / 2f)
        // Petite pilule : on resserre l'épaisseur du bord et la déformation
        val bevel = min(18f * density, min(pill.width(), ph) * 0.45f)
        val refract = s.refraction / 100f * min(26f * density, ph * 0.6f)
        val key = "${area.left.toInt()}|${area.top.toInt()}|${w.toInt()}|${h.toInt()}|${pill.left.toInt()}|${pill.width().toInt()}|${ph.toInt()}|${r.toInt()}|" +
            "${sec?.left?.toInt()}|${sec?.width()?.toInt()}|${sec?.height()?.toInt()}|${radii?.joinToString(",") { it.toInt().toString() }}|$s"

        if (key != lastKey) {
            try {
                node.setRenderEffect(effect(sh, area, pill, r, sec, secR, k, margin, bevel, refract, blur, s, radii))
            } catch (t: Throwable) {
                broken = true; log("verre liquide : effet impossible ($t)"); return false
            }
            lastKey = key
        }

        val recW = (w + 2 * margin).toInt(); val recH = (h + 2 * margin).toInt()
        node.setPosition(
            (area.left - margin).toInt(), (area.top - margin).toInt(),
            (area.left - margin).toInt() + recW, (area.top - margin).toInt() + recH
        )
        val rc = node.beginRecording(recW, recH)
        try {
            // Origine du nœud = point écran (vue + zone - marge)
            val ox = viewOnScreen[0] + area.left - margin
            val oy = viewOnScreen[1] + area.top - margin
            // La capture peut être plus petite que la pilule pendant qu'elle grandit :
            // on étire ses bords (CLAMP) plutôt que de laisser du noir
            if (backdrop !== shaderBitmap) {
                shaderBitmap = backdrop
                bmpPaint.shader = BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            matrix.setScale(
                backdropRect.width().toFloat() / backdrop.width,
                backdropRect.height().toFloat() / backdrop.height
            )
            matrix.postTranslate(backdropRect.left - ox, backdropRect.top - oy)
            bmpPaint.shader.setLocalMatrix(matrix)
            rc.drawRect(0f, 0f, recW.toFloat(), recH.toFloat(), bmpPaint)
        } finally {
            node.endRecording()
        }
        canvas.drawRenderNode(node)
        return true
    }

    private fun effect(
        sh: RuntimeShader, area: RectF, pill: RectF, r: Float, sec: RectF?, secR: Float, k: Float,
        margin: Int, bevel: Float, refract: Float, blur: Float, s: GlassSettings, radii: FloatArray?,
    ): RenderEffect {
        val m = margin.toFloat()
        val w = area.width(); val h = area.height()
        val cx = pill.centerX() - area.left; val cy = pill.centerY() - area.top
        sh.setFloatUniform("margin", m)
        sh.setFloatUniform("viewSize", w, h)
        sh.setFloatUniform("shape1", cx, cy, pill.width() / 2f, pill.height() / 2f)
        val hMax = pill.height() / 2f
        if (radii != null && radii.size == 4) sh.setFloatUniform("radii1", min(radii[0], hMax), min(radii[1], hMax), min(radii[2], hMax), min(radii[3], hMax))
        else sh.setFloatUniform("radii1", r, r, r, r)
        sh.setFloatUniform("shape1L", cx, cy, pill.width() / 2f, pill.height() / 2f)
        sh.setFloatUniform("rimSoft", 1.5f * density)
        if (sec != null && !sec.isEmpty) {
            sh.setFloatUniform("shape2", sec.centerX() - area.left, sec.centerY() - area.top, sec.width() / 2f, sec.height() / 2f)
            sh.setFloatUniform("radius2", min(secR, min(sec.width(), sec.height()) / 2f))
            sh.setFloatUniform("blendK", k)
        } else {
            sh.setFloatUniform("shape2", 0f, 0f, 0f, 0f)
            sh.setFloatUniform("radius2", 0f)
            sh.setFloatUniform("blendK", 0f)
        }
        sh.setFloatUniform("bevel", bevel)
        sh.setFloatUniform("refractPx", refract)
        sh.setFloatUniform("falloff", 2f)
        sh.setFloatUniform("refractDir", -1f)
        sh.setFloatUniform("sampleLo", m + 1f, m + 1f)
        sh.setFloatUniform("sampleHi", m + w - 1f, m + h - 1f)
        sh.setFloatUniform("dispersion", s.dispersion / 100f * 0.35f)
        // Lumière venant du haut à gauche, comme dans la bibliothèque
        sh.setFloatUniform("lightDir", 0.866f, 0.5f)
        sh.setFloatUniform("specStrength", s.highlight / 100f * 1.2f)
        sh.setFloatUniform("rimBandMax", 6f * density)
        sh.setFloatUniform("tintColor", 0f, 0f, 0f, 0f)
        sh.setFloatUniform("adaptiveTint", 0f)
        sh.setFloatUniform("glassTint", 0f, 0f, 0f, 0f)
        sh.setFloatUniform("dimAmount", 0f)
        sh.setFloatUniform("satFactor", 1.35f)
        sh.setFloatUniform("press", 0f)
        sh.setFloatUniform("touchPos", 0f, 0f)
        sh.setFloatUniform("touchAmp", 0f)

        val lens = RenderEffect.createRuntimeShaderEffect(sh, "content")
        return if (blur > 0.5f) {
            RenderEffect.createChainEffect(lens, RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP))
        } else lens
    }
}
