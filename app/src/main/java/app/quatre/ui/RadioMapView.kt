package app.quatre.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import app.quatre.audio.Station
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Carte du monde minimaliste : pas de fond de carte, ce sont les stations elles-mêmes (un point chacune)
 * qui dessinent les continents. Glisser = se promener, pincer = zoomer, toucher un point = écouter.
 */
class RadioMapView(ctx: Context) : View(ctx) {
    var stations: List<Station> = emptyList()
        set(v) { field = v.filter { it.hasGeo }; invalidate() }
    var keyword = ""
        set(v) { field = v; invalidate() }
    var current: Station? = null
        set(v) { field = v; invalidate() }
    var onPick: ((Station) -> Unit)? = null

    private var zoom = 1f
    private var cx = 10.0      // longitude au centre
    private var cy = 30.0      // latitude au centre
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.MONO_BOLD; textSize = Ui.dp(ctx, 11f) }

    private fun pxPerDeg() = width / 360f * zoom
    private fun sx(lon: Double) = (width / 2f + (lon - cx) * pxPerDeg()).toFloat()
    private fun sy(lat: Double) = (height / 2f - (lat - cy) * pxPerDeg()).toFloat()

    fun centerOn(s: Station) { cx = s.lon; cy = s.lat; zoom = max(zoom, 3f); invalidate() }

    override fun onDraw(c: Canvas) {
        c.drawColor(Ui.PANEL)
        // quadrillage discret (méridiens / parallèles tous les 30°)
        p.color = Ui.withAlpha(Ui.TEXT, 0x14); p.strokeWidth = 1f
        var lon = -180.0
        while (lon <= 180) { val x = sx(lon); c.drawLine(x, sy(85.0), x, sy(-85.0), p); lon += 30 }
        var lat = -60.0
        while (lat <= 60) { val y = sy(lat); c.drawLine(sx(-180.0), y, sx(180.0), y, p); lat += 30 }
        p.color = Ui.withAlpha(Ui.TEXT, 0x30); val ey = sy(0.0); c.drawLine(sx(-180.0), ey, sx(180.0), ey, p)

        // stations : gris = autres, noir = correspond au mot-clé
        val r = Ui.dp(context, 1.6f) * min(2.2f, 0.8f + zoom * 0.25f)
        val k = keyword
        for (s in stations) {
            val x = sx(s.lon); val y = sy(s.lat)
            if (x < -10 || x > width + 10 || y < -10 || y > height + 10) continue
            val m = s.matches(k)
            p.color = if (m) Ui.TEXT else Ui.withAlpha(Ui.TEXT, 0x30)
            c.drawCircle(x, y, if (m) r else r * 0.7f, p)
        }
        // station en cours
        current?.takeIf { it.hasGeo }?.let { s ->
            val x = sx(s.lon); val y = sy(s.lat)
            p.color = Ui.withAlpha(Ui.AMBER, 0x55); c.drawCircle(x, y, Ui.dp(context, 14f), p)
            p.color = Ui.AMBER; c.drawCircle(x, y, Ui.dp(context, 5f), p)
            txt.color = Ui.TEXT
            val label = s.name.take(28)
            val tw = txt.measureText(label)
            val lx = (x + Ui.dp(context, 10f)).coerceAtMost(width - tw - Ui.dp(context, 4f))
            c.drawText(label, lx, y - Ui.dp(context, 10f), txt)
        }
    }

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoom = (zoom * d.scaleFactor * d.scaleFactor).coerceIn(1f, 40f); invalidate(); return true
        }
    })
    private var lastX = 0f; private var lastY = 0f; private var downX = 0f; private var downY = 0f
    private var moved = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = e.x; lastY = e.y; downX = e.x; downY = e.y; moved = false
            }
            MotionEvent.ACTION_MOVE -> if (e.pointerCount == 1 && !scaler.isInProgress) {
                val dx = e.x - lastX; val dy = e.y - lastY
                if (abs(e.x - downX) + abs(e.y - downY) > Ui.dp(context, 8f)) moved = true
                cx = (cx - dx / pxPerDeg()).coerceIn(-180.0, 180.0)
                cy = (cy + dy / pxPerDeg()).coerceIn(-70.0, 80.0)
                lastX = e.x; lastY = e.y; invalidate()
            } else moved = true
            MotionEvent.ACTION_UP -> if (!moved) pickAt(e.x, e.y)
        }
        return true
    }

    /** Toucher : la station correspondante la plus proche du doigt. */
    private fun pickAt(x: Float, y: Float) {
        var best: Station? = null; var bd = Ui.dp(context, 28f).let { it * it }
        for (s in stations) {
            if (!s.matches(keyword)) continue
            val dx = sx(s.lon) - x; val dy = sy(s.lat) - y
            val d = dx * dx + dy * dy
            if (d < bd) { bd = d; best = s }
        }
        best?.let { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); current = it; onPick?.invoke(it) }
    }
}
