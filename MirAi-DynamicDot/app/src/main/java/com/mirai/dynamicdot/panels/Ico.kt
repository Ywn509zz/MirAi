package com.mirai.dynamicdot.panels

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import com.mirai.dynamicdot.dot.log

/**
 * Pictogrammes au trait, dessinés sur une grille de 24 (syntaxe SVG). Pas de ressources :
 * ce code tourne dans SystemUI, qui ne voit pas les ressources du module.
 */
class Ico(private val kind: Kind, iconColor: Int) : Drawable() {

    enum class Kind(val d: String, val fill: Boolean = false) {
        WIFI("M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.4v0.2"),
        BLUETOOTH("M7 7l10 10-5 5V2l5 5L7 17"),
        PLANE("M21 16v-2l-8-5V3.5a1.5 1.5 0 0 0-3 0V9l-8 5v2l8-2.5V19l-2 1.5V22l3.5-1 3.5 1v-1.5L13 19v-5.5z", true),
        DATA("M5 19v-2M10 19v-6M15 19v-10M20 19V5"),
        FLASHLIGHT("M8 2h8v4l-2 3v13h-4V9L8 6zM12 13v2"),
        ROTATION("M4 12a8 8 0 0 1 14-5.3M20 12a8 8 0 0 1-14 5.3M18 2v5h-5M6 22v-5h5"),
        MOON("M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z", true),
        TIMER("M12 21a8 8 0 1 0 0-16a8 8 0 0 0 0 16zM12 9v4l2.5 2M10 2h4"),
        CAMERA("M4 7h3l2-3h6l2 3h3v13H4zM12 17a3.5 3.5 0 1 0 0-7a3.5 3.5 0 0 0 0 7z"),
        GEAR("M21.29 10.02L21.29 13.98L18.83 13.52L17.90 15.76L19.97 17.17L17.17 19.97L15.76 17.90L13.52 18.83L13.98 21.29L10.02 21.29L10.48 18.83L8.24 17.90L6.83 19.97L4.03 17.17L6.10 15.76L5.17 13.52L2.71 13.98L2.71 10.02L5.17 10.48L6.10 8.24L4.03 6.83L6.83 4.03L8.24 6.10L10.48 5.17L10.02 2.71L13.98 2.71L13.52 5.17L15.76 6.10L17.17 4.03L19.97 6.83L17.90 8.24L18.83 10.48zM12 15a3 3 0 1 0 0-6a3 3 0 0 0 0 6z"),
        SCREENSHOT("M3 8V3h5M16 3h5v5M21 16v5h-5M8 21H3v-5"),
        SUN("M12 16a4 4 0 1 0 0-8a4 4 0 0 0 0 8zM12 2v2M12 20v2M2 12h2M20 12h2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"),
        SPEAKER("M4 9h4l5-4v14l-5-4H4zM16.5 9a4 4 0 0 1 0 6M19 6.5a8 8 0 0 1 0 11"),
        LOCATION("M12 22s7-7 7-12a7 7 0 0 0-14 0c0 5 7 12 7 12zM12 12.5a2.5 2.5 0 1 0 0-5a2.5 2.5 0 0 0 0 5z"),
        CONTRAST("M12 21a9 9 0 1 0 0-18a9 9 0 0 0 0 18zM12 3v18M12 7h4M12 11h6M12 15h5"),
        BATTERY("M3 7h15v10H3zM21 10v4M7 12h7"),
        CALCULATOR("M6 2h12v20H6zM9 6h6M9 11h0.01M12 11h0.01M15 11h0.01M9 15h0.01M12 15h0.01M15 15h0.01M9 19h6"),
        PLUS("M12 5v14M5 12h14"),
        MINUS("M6 12h12"),
        CLOSE("M6 6l12 12M18 6L6 18"),
        BELL("M6 16v-5a6 6 0 0 1 12 0v5l2 2H4zM10 20a2 2 0 0 0 4 0"),
        GRID("M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z"),
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = iconColor
        style = if (kind.fill) Paint.Style.FILL else Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val src: Path? = parse(kind.d)
    private val path = Path()
    private val m = Matrix()

    fun setColor(c: Int) { paint.color = c; invalidateSelf() }

    override fun onBoundsChange(b: android.graphics.Rect) {
        val s = minOf(b.width(), b.height()) / 24f
        m.setScale(s, s)
        m.postTranslate(b.exactCenterX() - 12f * s, b.exactCenterY() - 12f * s)
        path.reset()
        src?.transform(m, path)
        paint.strokeWidth = 2f * s
    }

    override fun draw(c: Canvas) { c.drawPath(path, paint) }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        private val cache = HashMap<String, Path?>()
        /** android.util.PathParser est interne à Android mais présent partout (SystemUI y a accès). */
        private fun parse(d: String): Path? = cache.getOrPut(d) {
            try {
                Class.forName("android.util.PathParser").getMethod("createPathFromPathData", String::class.java)
                    .invoke(null, d) as Path
            } catch (t: Throwable) {
                log("pictogramme illisible : $t"); null
            }
        }
    }
}
