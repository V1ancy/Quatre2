package app.quatre.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import app.quatre.audio.Engine
import app.quatre.audio.FxSlot
import app.quatre.audio.Tape
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Page FX de l'onglet MIX : par piste, TILT (cran au centre) et départs A / B ;
 * à droite, l'effet de chaque départ (toucher le nom pour changer) et ses trois réglages.
 * Potards : glisser verticalement, double-tap = valeur par défaut.
 */
class MixFxView(ctx: Context, private val engine: Engine) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MONO_BOLD }
    private val r = RectF()

    /** Un potard : position, lecture/écriture de la valeur 0..1 (ou -1..1 si bipolaire), libellé. */
    private class Knob(
        val get: () -> Float, val set: (Float) -> Unit,
        val label: () -> String, val bipolar: Boolean = false, val def: Float = 0f,
        val value: (() -> String)? = null, val snaps: (() -> FloatArray)? = null,
    ) { var cx = 0f; var cy = 0f; var rad = 0f }

    private val knobs = ArrayList<Knob>()
    private val slotHeads = arrayOf(RectF(), RectF())
    /** Bouton d'entrée de chaque piste dans la chaîne : — / A / B. */
    private val entry = Array(Tape.TRACKS) { RectF() }
    private val slotOf = arrayOf(engine.fxA, engine.fxB)

    init {
        for (t in 0 until Tape.TRACKS) {
            knobs.add(Knob({ engine.trackTilt[t] }, { engine.trackTilt[t] = it }, { "TILT" }, bipolar = true,
                value = { val v = engine.trackTilt[t] * 6; if (abs(v) < 0.05f) "0 dB" else String.format("%+.1f", v) }))
        }
        for (slot in slotOf) {
            knobs.add(Knob({ slot.p1 }, { slot.p1 = it }, { arrayOf("DECAY", "TEMPS", "DRIVE")[slot.type] }, def = 0.5f,
                value = { p1Text(slot) }, snaps = { if (slot.type == FxSlot.DELAY) delaySnaps() else FloatArray(0) }))
            knobs.add(Knob({ slot.p2 }, { slot.p2 = it }, { arrayOf("SOMBRE", "RÉPÉT.", "TON")[slot.type] }, def = 0.4f,
                value = { p2Text(slot) }))
            knobs.add(Knob({ slot.mix }, { slot.mix = it }, { if (slot.mix <= 0f) "OFF" else "WET" }, def = 0f,
                value = { if (slot.mix <= 0f) "OFF" else "${(slot.mix * 100).roundToInt()}%" }))
        }
    }

    private fun p1Text(s: FxSlot): String = when (s.type) {
        FxSlot.REVERB -> if (s.p1 > 0.9f) "∞" else String.format("%.1fs", 0.25 * Math.pow(60.0, (s.p1 / 0.9).toDouble()))
        FxSlot.DELAY -> {
            val ms = FxSlot.delayMs(s.p1)
            val beat = 60000.0 / engine.bpm
            val names = arrayOf("1/16" to 0.25, "1/8" to 0.5, "1/8." to 0.75, "1/4" to 1.0, "1/4." to 1.5, "1/2" to 2.0)
            names.firstOrNull { abs(it.second * beat - ms) < 1.0 }?.first ?: "${ms.roundToInt()}ms"
        }
        else -> "${(s.p1 * 100).roundToInt()}%"
    }

    private fun p2Text(s: FxSlot): String = when (s.type) {
        FxSlot.DELAY -> if (s.p2 > 0.9f) "∞" else "${(s.p2 * 100).roundToInt()}%"
        else -> "${(s.p2 * 100).roundToInt()}%"
    }

    /** Repères du delay calés sur le tempo (aimantation légère), en position 0..1 de la commande. */
    private fun delaySnaps(): FloatArray {
        val beat = 60000.0 / engine.bpm
        return doubleArrayOf(0.25, 0.5, 0.75, 1.0, 1.5, 2.0).map { beat * it }
            .filter { it in 20.0..1500.0 }.map { FxSlot.delayPos(it) }.toFloatArray()
    }

    private val strips get() = Tape.TRACKS
    private val headW get() = Ui.dp(context, 62f)

    /** Rangée du haut : les 4 TILT (petits). Dessous : une rangée par effet, nom à gauche + 3 gros potards. */
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val tiltRowH = h * 0.34f
        val sw = w / strips.toFloat()
        val small = min(Ui.dp(context, 13f), tiltRowH * 0.28f)
        for (t in 0 until strips) {
            val kn = knobs[t]
            kn.cx = sw * (t + 0.5f); kn.cy = tiltRowH * 0.40f; kn.rad = small
            // bouton d'entrée à droite du potard
            val bx = kn.cx + small + Ui.dp(context, 7f); val bw = Ui.dp(context, 24f); val bh = Ui.dp(context, 22f)
            entry[t].set(bx, kn.cy - bh / 2, bx + bw, kn.cy + bh / 2)
        }
        val rowH = (h - tiltRowH) / 2f
        val big = min(Ui.dp(context, 20f), rowH * 0.30f)
        val x0 = headW + Ui.dp(context, 8f)
        val colW = (w - x0) / 3f
        for (sIdx in 0..1) {
            val top = tiltRowH + sIdx * rowH
            slotHeads[sIdx].set(0f, top + rowH * 0.18f, headW, top + rowH * 0.62f)
            for (k in 0 until 3) {
                val kn = knobs[strips + sIdx * 3 + k]
                kn.cx = x0 + colW * (k + 0.5f); kn.cy = top + rowH * 0.40f; kn.rad = big
            }
        }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Ui.BG)
        val sw = width / strips.toFloat()
        val tiltRowH = height * 0.34f
        // pastilles de piste à gauche de chaque TILT
        txt.textSize = Ui.dp(context, 8.5f)
        for (t in 0 until strips) {
            val k = knobs[t]
            r.set(k.cx - k.rad - Ui.dp(context, 22f), k.cy - Ui.dp(context, 8f), k.cx - k.rad - Ui.dp(context, 6f), k.cy + Ui.dp(context, 8f))
            p.style = Paint.Style.FILL; p.color = Ui.TRACK[t]; c.drawRoundRect(r, 4f, 4f, p)
            txt.color = Ui.PANEL; c.drawText("${t + 1}", r.centerX(), r.centerY() + Ui.dp(context, 3.2f), txt)
        }
        // bouton d'entrée par piste : — (direct), A (entre en A puis B), B (entre en B)
        txt.textSize = Ui.dp(context, 10f)
        for (t in 0 until strips) {
            val rect = entry[t]; val st = engine.trackFx[t]
            p.style = Paint.Style.FILL; p.color = if (st != 0) Ui.AMBER else Ui.PANEL; c.drawRoundRect(rect, 4f, 4f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1f); p.color = Ui.TEXT; c.drawRoundRect(rect, 4f, 4f, p)
            p.style = Paint.Style.FILL
            txt.color = if (st != 0) Ui.ON_ACCENT else Ui.TEXT
            c.drawText(arrayOf("—", "A", "B")[st], rect.centerX(), rect.centerY() + Ui.dp(context, 3.5f), txt)
        }
        p.color = Ui.LINE; c.drawRect(0f, tiltRowH, width.toFloat(), tiltRowH + Ui.dp(context, 1f), p)
        // têtes des effets + liaison A → B
        for (sIdx in 0..1) {
            val hr = slotHeads[sIdx]
            p.style = Paint.Style.FILL; p.color = if (slotOf[sIdx].mix > 0f) Ui.AMBER else Ui.PANEL
            c.drawRoundRect(hr, 6f, 6f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1f); p.color = Ui.TEXT; c.drawRoundRect(hr, 6f, 6f, p)
            p.style = Paint.Style.FILL
            txt.color = if (slotOf[sIdx].mix > 0f) Ui.ON_ACCENT else Ui.TEXT; txt.textSize = Ui.dp(context, 10f)
            c.drawText((if (sIdx == 0) "A " else "B ") + FxSlot.NAMES[slotOf[sIdx].type], hr.centerX(), hr.centerY() + Ui.dp(context, 3.5f), txt)
        }
        // la chaîne va de A vers B
        p.color = Ui.DIM
        val ax = slotHeads[0].centerX()
        c.drawRect(ax - 0.5f, slotHeads[0].bottom + Ui.dp(context, 2f), ax + 0.5f, slotHeads[1].top - Ui.dp(context, 4f), p)
        txt.textSize = Ui.dp(context, 8f); txt.color = Ui.DIM
        c.drawText("▼", ax, slotHeads[1].top - Ui.dp(context, 1f), txt)
        for ((i, k) in knobs.withIndex()) drawKnob(c, k, i == active)
        if (active >= 0) drawPopup(c, knobs[active])
    }

    /** Aperçu agrandi au-dessus du doigt : nom, valeur et barre de course. */
    private fun drawPopup(c: Canvas, k: Knob) {
        val w = Ui.dp(context, 120f); val h = Ui.dp(context, 50f)
        val x = (touchX - w / 2).coerceIn(Ui.dp(context, 4f), width - w - Ui.dp(context, 4f))
        val y = (touchY - h - Ui.dp(context, 44f)).coerceAtLeast(Ui.dp(context, 2f))
        r.set(x, y, x + w, y + h)
        p.style = Paint.Style.FILL; p.color = Ui.TEXT; c.drawRoundRect(r, 8f, 8f, p)
        txt.color = Ui.DIM; txt.textSize = Ui.dp(context, 8f)
        c.drawText(k.label(), r.centerX(), y + Ui.dp(context, 13f), txt)
        txt.color = Ui.PANEL; txt.textSize = Ui.dp(context, 15f)
        c.drawText(k.value?.invoke() ?: "", r.centerX(), y + Ui.dp(context, 31f), txt)
        val bx0 = x + Ui.dp(context, 10f); val bx1 = x + w - Ui.dp(context, 10f); val by = y + h - Ui.dp(context, 9f)
        p.color = Ui.DIM; c.drawRect(bx0, by - 1.5f, bx1, by + 1.5f, p)
        p.color = Ui.AMBER
        val v = k.get()
        if (k.bipolar) {
            val mid = (bx0 + bx1) / 2; val xv = mid + v * (bx1 - bx0) / 2
            c.drawRect(minOf(mid, xv), by - 2f, maxOf(mid, xv), by + 2f, p)
        } else c.drawRect(bx0, by - 2f, bx0 + (bx1 - bx0) * v, by + 2f, p)
    }

    private fun drawKnob(c: Canvas, k: Knob, hot: Boolean) {
        val v = k.get()
        val n = if (k.bipolar) (v + 1) / 2 else v
        p.style = Paint.Style.FILL; p.color = Ui.PANEL; c.drawCircle(k.cx, k.cy, k.rad, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1.2f); p.color = Ui.TEXT
        c.drawCircle(k.cx, k.cy, k.rad, p)
        // arc de valeur
        val arcR = k.rad + Ui.dp(context, 3f)
        r.set(k.cx - arcR, k.cy - arcR, k.cx + arcR, k.cy + arcR)
        p.color = Ui.AMBER; p.strokeWidth = Ui.dp(context, 2f)
        if (k.bipolar) c.drawArc(r, 270f, (v * 135f), false, p) else c.drawArc(r, 135f, n * 270f, false, p)
        // repères aimantés (delay)
        k.snaps?.invoke()?.forEach { s ->
            val a = Math.toRadians((135 + s * 270).toDouble())
            p.color = Ui.DIM; p.style = Paint.Style.FILL
            c.drawCircle((k.cx + cos(a) * (arcR + Ui.dp(context, 3f))).toFloat(), (k.cy + sin(a) * (arcR + Ui.dp(context, 3f))).toFloat(), Ui.dp(context, 1.2f), p)
            p.style = Paint.Style.STROKE
        }
        // aiguille
        val ang = Math.toRadians((135 + n * 270).toDouble())
        p.color = if (hot) Ui.AMBER else Ui.TEXT; p.strokeWidth = Ui.dp(context, 2f)
        c.drawLine(k.cx, k.cy, (k.cx + cos(ang) * k.rad * 0.8f).toFloat(), (k.cy + sin(ang) * k.rad * 0.8f).toFloat(), p)
        p.style = Paint.Style.FILL
        txt.textSize = Ui.dp(context, 7.5f); txt.color = if (hot) Ui.AMBER else Ui.DIM
        c.drawText(if (hot) (k.value?.invoke() ?: "") else k.label(), k.cx, k.cy + k.rad + Ui.dp(context, 13f), txt)
    }

    // ------------------------------------------------------------------ gestes
    private var active = -1
    private var startY = 0f
    private var startV = 0f
    private var lastTap = 0L
    private var lastTapIdx = -1

    /** Grande zone de prise : le potard le plus proche du doigt, où que l'on touche. */
    private fun hit(x: Float, y: Float): Int {
        var best = -1; var bd = Float.MAX_VALUE
        for ((i, k) in knobs.withIndex()) {
            val d = (x - k.cx) * (x - k.cx) + (y - k.cy) * (y - k.cy)
            if (d < bd) { bd = d; best = i }
        }
        return best
    }
    private var touchX = 0f; private var touchY = 0f; private var startX = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                for (t in 0 until strips) {
                    val en = entry[t]; val pad = Ui.dp(context, 5f)
                    if (e.x in en.left - pad..en.right + pad && e.y in en.top - pad..en.bottom + pad) {
                        engine.trackFx[t] = (engine.trackFx[t] + 1) % 3
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); invalidate(); return true
                    }
                }
                for (sIdx in 0..1) if (slotHeads[sIdx].contains(e.x, e.y)) {
                    val s = slotOf[sIdx]; s.type = (s.type + 1) % 3
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    invalidate(); return true
                }
                active = hit(e.x, e.y)
                if (active >= 0) {
                    val now = SystemClock.uptimeMillis()
                    val k = knobs[active]
                    if (active == lastTapIdx && now - lastTap < 300) { k.set(k.def); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    lastTap = now; lastTapIdx = active
                    startY = e.y; startX = e.x; startV = k.get()
                    touchX = e.x; touchY = e.y
                }
            }
            MotionEvent.ACTION_MOVE -> if (active >= 0) {
                val k = knobs[active]
                val range = if (k.bipolar) 2f else 1f
                // vers le haut ou vers la droite = plus ; grande course (le doigt peut sortir du potard)
                val delta = ((startY - e.y) + (e.x - startX)) / Ui.dp(context, 230f)
                var v = (startV + delta * range).coerceIn(if (k.bipolar) -1f else 0f, 1f)
                touchX = e.x; touchY = e.y
                val old = k.get()
                if (k.bipolar && abs(v) < 0.06f) v = 0f
                var snapped = k.bipolar && v == 0f
                k.snaps?.invoke()?.firstOrNull { abs(it - v) < 0.012f }?.let { v = it; snapped = true }
                if (v != old && snapped) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                k.set(v)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> active = -1
        }
        invalidate()
        return true
    }
}
