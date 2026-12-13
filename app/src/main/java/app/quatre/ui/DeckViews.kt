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
import app.quatre.audio.Tape
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Bandeau compact : deux petites bobines + compteur. Purement visuel. */
class ReelsView(ctx: Context, private val engine: Engine, private val side: Int = 0) : View(ctx) {
    /** Toucher une bobine (gauche ou droite). Toucher le compteur au centre = onCounterClick. */
    var onReelClick: (() -> Unit)? = null
    var onCounterClick: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val onReel = side != 0 || e.x < height * 1.1f || e.x > width - height * 1.1f
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (onReel) onReelClick?.invoke() else onCounterClick?.invoke()
        }
        return true
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.MONO; color = Ui.TEXT; textAlign = Paint.Align.CENTER }

    override fun onDraw(c: Canvas) {
        val pos = engine.position
        val sr = engine.sampleRate.toDouble()
        val total = max(max(engine.tape.length.toDouble(), pos), sr * 180)
        val frac = (pos / total).coerceIn(0.0, 1.0)
        val h = height.toFloat(); val w = width.toFloat()
        val rMax = h * 0.40f; val rHub = rMax * 0.42f
        val cy = h / 2
        val cxL = if (side != 0) w / 2 else h * 0.5f; val cxR = if (side != 0) w / 2 else w - h * 0.5f
        val rL = (rHub + (rMax - rHub) * sqrt(1 - frac)).toFloat()
        val rR = (rHub + (rMax - rHub) * sqrt(frac)).toFloat()
        if (side <= 0) drawReel(c, cxL, cy, rMax, rL, rHub, (pos / sr * 2.2 / (rL / rMax)).toFloat())
        if (side >= 0) drawReel(c, cxR, cy, rMax, rR, rHub, (pos / sr * 2.2 / (rR / rMax)).toFloat())
        if (side != 0) return

        val secs = pos / sr
        val m = (secs / 60).toInt(); val s = secs - m * 60
        val fpb = engine.framesPerBeat; val bpb = max(1, engine.beatsPerBar)
        val beat = floor(pos / fpb).toLong()
        val recording = engine.liveTakes.any { it != null }
        txt.typeface = Ui.MONO_BOLD; txt.textSize = Ui.dp(context, 18f)
        txt.color = if (recording) Ui.RED else Ui.TEXT
        c.drawText(String.format("%02d:%05.2f", m, s), w / 2, cy + Ui.dp(context, 2f), txt)
        txt.typeface = Ui.MONO; txt.textSize = Ui.dp(context, 9.5f); txt.color = Ui.DIM
        val rate = engine.currentRate
        val extra = if (abs(rate) > 0.001 && abs(abs(rate) - 1) > 0.002)
            String.format("  %s%+.1f ST", if (rate < 0) "◀ " else "", 12 * log2(abs(rate))) else if (rate < 0) "  ◀" else ""
        c.drawText("MESURE ${beat / bpb + 1}.${beat % bpb + 1}$extra", w / 2, cy + Ui.dp(context, 16f), txt)
    }

    private fun drawReel(c: Canvas, cx: Float, cy: Float, rMax: Float, r: Float, hub: Float, angle: Float) {
        p.style = Paint.Style.FILL
        p.color = Ui.PANEL; c.drawCircle(cx, cy, rMax, p)
        p.color = Ui.TEXT; c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1.5f)
        if (engine.mojo.enabled) { p.color = Ui.AMBER; p.strokeWidth = Ui.dp(context, 2.5f) }
        c.drawCircle(cx, cy, rMax, p)
        p.style = Paint.Style.FILL; p.color = Ui.PANEL
        c.drawCircle(cx, cy, hub, p)
        p.color = Ui.AMBER
        for (k in 0 until 3) {
            val a = angle + k * (2 * PI / 3).toFloat()
            c.drawCircle(cx + cos(a) * hub * 0.62f, cy + sin(a) * hub * 0.62f, hub * 0.2f, p)
        }
        p.color = Ui.TEXT; c.drawCircle(cx, cy, hub * 0.22f, p)
    }
}

/** Compteur compact : temps + mesure sur une ligne (toucher = aller à une mesure). */
class CounterView(ctx: Context, private val engine: Engine) : View(ctx) {
    var onClick: (() -> Unit)? = null
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.MONO_BOLD; textSize = Ui.dp(ctx, 16f) }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.MONO; textSize = Ui.dp(ctx, 8.5f); color = Ui.DIM }
    init { isClickable = true; setOnClickListener { onClick?.invoke() } }
    override fun onDraw(c: Canvas) {
        val pos = engine.position; val sr = engine.sampleRate.toDouble()
        val secs = pos / sr; val m = (secs / 60).toInt(); val s = secs - m * 60
        val bpb = max(1, engine.beatsPerBar); val beat = floor(pos / engine.framesPerBeat).toLong()
        big.color = if (engine.liveTakes.any { it != null }) Ui.RED else Ui.TEXT
        val t = String.format("%02d:%05.2f", m, s)
        val y = height / 2f + big.textSize * 0.36f
        c.drawText(t, 0f, y, big)
        val rate = engine.currentRate
        val extra = if (abs(rate) > 0.001 && abs(abs(rate) - 1) > 0.002) String.format(" %+.1fST", 12 * log2(abs(rate))) else if (rate < 0) " ◀" else ""
        c.drawText("MES. ${beat / bpb + 1}.${beat % bpb + 1}$extra", big.measureText(t) + Ui.dp(context, 6f), y, small)
    }
}

/**
 * Tirette de vitesse verticale façon platine : ±12 demi-tons, cran magnétique au zéro.
 * Haut = plus vite.
 */
class SpeedFader(ctx: Context, private val onChange: (Int) -> Unit) : View(ctx) {
    var cents = 0
        set(v) { field = v.coerceIn(-RANGE, RANGE); invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MONO_BOLD }
    private val r = RectF()
    private val labelH get() = Ui.dp(context, 16f)
    private val pad get() = Ui.dp(context, 12f)
    private var dragOff = 0f

    private fun trackTop() = pad
    private fun trackBottom() = height - labelH - pad
    private fun yOf(c: Int) = trackTop() + (trackBottom() - trackTop()) * (1 - (c + RANGE) / (2f * RANGE))
    private fun centsAt(y: Float) = ((1 - (y - trackTop()) / (trackBottom() - trackTop())) * 2 * RANGE - RANGE).toInt()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val bottom = height - labelH
        r.set(Ui.dp(context, 4f), 1f, w - Ui.dp(context, 4f), bottom - 1f)
        p.style = Paint.Style.FILL; p.color = Ui.PANEL; c.drawRoundRect(r, 8f, 8f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1f); p.color = Ui.TEXT; c.drawRoundRect(r, 8f, 8f, p)
        p.style = Paint.Style.FILL
        p.color = Ui.LINE; c.drawRect(w / 2 - 2, trackTop(), w / 2 + 2, trackBottom(), p)
        val zy = yOf(0)
        p.color = Ui.AMBER; c.drawRect(r.left, zy - 1, r.right, zy + 1, p)
        txt.textSize = Ui.dp(context, 7f); txt.color = Ui.DIM
        c.drawText("+12", w / 2, Ui.dp(context, 9f), txt)
        c.drawText("−12", w / 2, bottom - Ui.dp(context, 3f), txt)
        val y = yOf(cents)
        r.set(r.left + 3, y - Ui.dp(context, 9f), r.right - 3, y + Ui.dp(context, 9f))
        p.color = Ui.TEXT; c.drawRoundRect(r, 6f, 6f, p)
        p.color = Ui.AMBER; c.drawRect(r.left + 6, y - 1, r.right - 6, y + 1, p)
        txt.textSize = Ui.dp(context, 9.5f); txt.color = if (cents == 0) Ui.TEXT else Ui.AMBER
        c.drawText(String.format("%+.1f", cents / 100.0).replace("+0.0", "0.0"), w / 2, height - Ui.dp(context, 3f), txt)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val y = yOf(cents)
                // on attrape la tirette là où elle est (pas de saut si on touche la poignée)
                dragOff = if (abs(e.y - y) < Ui.dp(context, 18f)) e.y - y else 0f
                move(e.y - dragOff)
            }
            MotionEvent.ACTION_MOVE -> move(e.y - dragOff)
        }
        return true
    }

    private fun move(y: Float) {
        var c = centsAt(y).coerceIn(-RANGE, RANGE)
        if (abs(c) < SNAP) c = 0
        if (c == 0 && cents != 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (c != cents) { cents = c; onChange(c) }
    }

    companion object { const val RANGE = 1200; const val SNAP = 35 }
}

/**
 * Molette. Elle tourne avec la bande.
 *  - Bande arrêtée : tourner navigue (lent = précis, rapide = grands sauts) ; la lancer lui donne de l'élan.
 *  - En lecture, centre : la main sur la bobine (on retient et on fait aller-venir la bande), relâcher = reprise.
 *  - En lecture, anneau : pitch bend (frotter accélère / ralentit), retour à la normale en lâchant.
 */
class JogView(ctx: Context, private val engine: Engine) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arcR = RectF()
    /** Frames de bande par radian à vitesse lente (1 tour ≈ 1 s de bande). */
    private val baseFramesPerRad get() = 1.0 * engine.sampleRate / (2 * PI)

    private enum class Mode { NONE, SCRUB, BEND }
    private var mode = Mode.NONE
    private var lastAngle = 0.0
    private var lastT = 0L
    private var omega = 0.0          // vitesse angulaire lissée (rad/s)
    private var tickAcc = 0.0
    private var target = 0.0
    private var flingVel = 0.0       // élan (frames/s) après un lancer
    private var lastFrameNs = 0L

    private fun radius() = min(width, height) * 0.46f

    /** Gain d'accélération : 1× en dessous d'un demi-tour/s, jusqu'à 10× au-delà de 3 tours/s. */
    private fun accel(w: Double): Double {
        val turns = abs(w) / (2 * PI)
        val t = ((turns - 0.5) / 2.5).coerceIn(0.0, 1.0)
        return 1 + 9 * t * t
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Ui.BG)
        val cx = width / 2f; val cy = height / 2f
        val r = radius()
        p.style = Paint.Style.FILL
        p.color = if (mode == Mode.SCRUB && engine.playing) Ui.PANEL2 else Ui.PANEL
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1.5f); p.color = Ui.TEXT
        c.drawCircle(cx, cy, r, p); c.drawCircle(cx, cy, r * RING, p)
        if (mode == Mode.BEND) {
            // anneau allumé pendant le pitch bend
            p.color = Ui.AMBER; p.strokeWidth = r * (1 - RING) * 0.55f
            c.drawCircle(cx, cy, r * (1 + RING) / 2, p)
        }
        p.style = Paint.Style.FILL
        val a = (engine.position / baseFramesPerRad).toFloat()
        p.color = if (mode == Mode.BEND) Ui.PANEL else Ui.TEXT
        for (k in 0 until 24) {
            val ang = a + k * (2 * PI / 24).toFloat()
            c.drawCircle(cx + cos(ang) * r * 0.91f, cy + sin(ang) * r * 0.91f, r * 0.022f, p)
        }
        p.color = if (mode == Mode.SCRUB) Ui.TEXT else Ui.AMBER
        c.drawCircle(cx + cos(a) * r * 0.55f, cy + sin(a) * r * 0.55f, r * 0.09f, p)
        p.color = Ui.TEXT; c.drawCircle(cx, cy, r * 0.11f, p)
        // rappel discret des deux zones (actives en lecture)
        lbl.color = if (mode == Mode.BEND) Ui.PANEL else Ui.DIM
        c.drawText("BEND", cx, cy - r * (1 + RING) / 2 + lbl.textSize * 0.35f, lbl)
        lbl.color = Ui.DIM
        c.drawText("BOBINE", cx, cy + r * 0.36f, lbl)
    }

    private val lbl = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Ui.MONO; textSize = Ui.dp(ctx, 7.5f); letterSpacing = 0.08f
    }

    /** Appelé à chaque frame par l'activité (même si l'onglet est caché). */
    fun tick() { if (flingVel != 0.0) stepFling() }

    /** Élan : la cible continue sur sa lancée et ralentit (frottement). */
    private fun stepFling() {
        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016 else ((now - lastFrameNs) / 1e9).coerceIn(0.0, 0.05)
        lastFrameNs = now
        target = max(0.0, target + flingVel * dt)
        engine.scrubTarget = target
        flingVel *= Math.exp(-2.8 * dt)
        if (abs(flingVel) < engine.sampleRate * 0.05 || target <= 0.0) {
            flingVel = 0.0; lastFrameNs = 0L
            if (mode == Mode.NONE) engine.scrubbing = false
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val dx = (e.x - width / 2f).toDouble(); val dy = (e.y - height / 2f).toDouble()
        val dist = sqrt(dx * dx + dy * dy)
        val r = radius()
        val ang = atan2(dy, dx)
        val now = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastAngle = ang; lastT = now; omega = 0.0
                flingVel = 0.0; lastFrameNs = 0L
                mode = if (engine.playing && !engine.recordEnabled && dist > r * RING) Mode.BEND else Mode.SCRUB
                if (mode == Mode.SCRUB) {
                    target = engine.position
                    engine.scrubTarget = target; engine.scrubbing = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                // près du centre l'angle n'a plus de sens : on ignore (évite les affolements)
                if (dist < r * 0.18) { lastAngle = ang; lastT = now; return true }
                var d = ang - lastAngle
                if (d > PI) d -= 2 * PI; if (d < -PI) d += 2 * PI
                val dt = max(4L, now - lastT) / 1000.0
                omega = omega * 0.6 + (d / dt) * 0.4
                lastAngle = ang; lastT = now
                when (mode) {
                    Mode.SCRUB -> {
                        // en lecture (main sur la bobine) : pas d'accélération, geste fidèle
                        val g = if (engine.playing) 1.0 else accel(omega)
                        target = max(0.0, target + d * baseFramesPerRad * g)
                        engine.scrubTarget = target
                    }
                    Mode.BEND -> {
                        // ±0.4 tour/s ≈ ±6 %, plafonné à ±35 %
                        engine.bend = (1 + (omega / (2 * PI)) * 0.15).coerceIn(0.65, 1.35)
                    }
                    else -> {}
                }
                tickAcc += d
                if (abs(tickAcc) > 2 * PI / 24) { tickAcc = 0.0; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val stale = now - lastT > 60      // doigt immobile avant de lâcher : pas d'élan
                if (mode == Mode.SCRUB && !engine.playing && !stale && abs(omega) > 2 * PI * 1.2) {
                    flingVel = omega * baseFramesPerRad * accel(omega)
                    lastFrameNs = 0L
                } else if (mode == Mode.SCRUB) engine.scrubbing = false
                if (mode == Mode.BEND) engine.bend = 1.0
                mode = Mode.NONE
            }
        }
        invalidate()
        return true
    }

    companion object { const val RING = 0.76f }
}

/** Table de mixage 4 tranches : pan, fader + vumètre, armement, mute, solo, entrée. */
class MixerView(ctx: Context, private val engine: Engine) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.MONO; textAlign = Paint.Align.CENTER }
    private val r = RectF()
    var onChanged: (() -> Unit)? = null

    private val panH get() = Ui.dp(context, 18f)
    private val btnH get() = Ui.dp(context, 26f)
    private val faderTop get() = panH + Ui.dp(context, 14f)
    private val faderBottom get() = height - btnH * 2 - Ui.dp(context, 14f)
    private val stripW get() = width / Tape.TRACKS.toFloat()
    private val maxGain = 1.25f

    override fun onDraw(c: Canvas) {
        c.drawColor(Ui.BG)
        val pad = Ui.dp(context, 8f)
        txt.textSize = Ui.dp(context, 9f)
        for (t in 0 until Tape.TRACKS) {
            val x0 = t * stripW + pad; val x1 = (t + 1) * stripW - pad
            val mid = (x0 + x1) / 2
            val col = Ui.TRACK[t]
            // pan : un point sur une ligne
            val py = panH / 2 + 2
            p.color = Ui.LINE; c.drawRect(x0, py, x1, py + 1, p)
            c.drawRect(mid, py - Ui.dp(context, 4f), mid + 1, py + Ui.dp(context, 5f), p)
            val px = mid + engine.trackPan[t] * (x1 - x0) / 2 * 0.9f
            p.color = col; c.drawCircle(px, py, Ui.dp(context, 4.5f), p)

            // fader fin + vumètre
            val ft = faderTop; val fb = faderBottom
            val fx = mid - Ui.dp(context, 4f)
            p.color = Ui.LINE; c.drawRoundRect(fx - 2, ft, fx + 2, fb, 2f, 2f, p)
            val unity = fb - (fb - ft) * (1f / maxGain)
            c.drawRect(fx - Ui.dp(context, 9f), unity, fx + Ui.dp(context, 9f), unity + 1, p)
            val mx = mid + Ui.dp(context, 10f)
            c.drawRect(mx - 1.5f, ft, mx + 1.5f, fb, p)
            val pk = min(1f, engine.trackPeak[t])
            p.color = if (pk > 0.98f) Ui.RED else Ui.AMBER
            c.drawRect(mx - 1.5f, fb - (fb - ft) * pk, mx + 1.5f, fb, p)
            val gy = fb - (fb - ft) * (engine.trackGain[t] / maxGain)
            r.set(fx - Ui.dp(context, 13f), gy - Ui.dp(context, 8f), fx + Ui.dp(context, 13f), gy + Ui.dp(context, 8f))
            p.color = Ui.TEXT; c.drawRoundRect(r, 5f, 5f, p)
            txt.color = Ui.PANEL; c.drawText("${t + 1}", r.centerX(), r.centerY() + Ui.dp(context, 3.5f), txt)

            // boutons : ● M / S IN
            val by0 = fb + Ui.dp(context, 8f)
            val cw = (x1 - x0) / 2
            button(c, x0, by0, x0 + cw - 2, by0 + btnH - 3, "●", engine.trackArmed[t], Ui.RED)
            button(c, x0 + cw + 2, by0, x1, by0 + btnH - 3, "M", engine.trackMute[t], Ui.AMBER)
            button(c, x0, by0 + btnH, x0 + cw - 2, by0 + btnH * 2 - 3, "S", engine.trackSolo[t], Ui.TEXT)
            button(c, x0 + cw + 2, by0 + btnH, x1, by0 + btnH * 2 - 3, arrayOf("L", "R", "LR")[engine.trackInput[t]], false, col)
        }
    }

    private fun button(c: Canvas, l: Float, t: Float, rr: Float, b: Float, label: String, on: Boolean, onCol: Int) {
        r.set(l, t, rr, b)
        p.color = if (on) onCol else Ui.PANEL; c.drawRoundRect(r, 4f, 4f, p)
        if (!on) { p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1f); p.color = Ui.TEXT; c.drawRoundRect(r, 4f, 4f, p); p.style = Paint.Style.FILL }
        txt.color = if (on) Ui.ON_ACCENT else Ui.TEXT
        c.drawText(label, r.centerX(), r.centerY() + Ui.dp(context, 3.5f), txt)
    }

    private var active = -1
    private var zone = 0   // 1 pan, 2 fader

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val t = (e.x / stripW).toInt().coerceIn(0, Tape.TRACKS - 1)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                active = t
                zone = when {
                    e.y < panH + Ui.dp(context, 8f) -> 1
                    e.y < faderBottom + Ui.dp(context, 4f) -> 2
                    else -> 0
                }
                if (zone == 0) {
                    val row = if (e.y < faderBottom + Ui.dp(context, 8f) + btnH) 0 else 1
                    val left = e.x - t * stripW < stripW / 2
                    when {
                        row == 0 && left -> engine.trackArmed[t] = !engine.trackArmed[t]
                        row == 0 -> engine.trackMute[t] = !engine.trackMute[t]
                        left -> engine.trackSolo[t] = !engine.trackSolo[t]
                        else -> {
                            val opts = if (engine.inputChannels >= 2) 3 else 1
                            engine.trackInput[t] = if (opts == 1) 2 else (engine.trackInput[t] + 1) % 3
                        }
                    }
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onChanged?.invoke()
                } else handleDrag(e)
            }
            MotionEvent.ACTION_MOVE -> handleDrag(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { active = -1; zone = 0; onChanged?.invoke() }
        }
        invalidate()
        return true
    }

    private fun handleDrag(e: MotionEvent) {
        val t = active; if (t < 0) return
        val x0 = t * stripW
        when (zone) {
            1 -> {
                var v = ((e.x - x0) / stripW * 2 - 1).coerceIn(-1f, 1f)
                if (abs(v) < 0.08f) v = 0f
                if (v == 0f && engine.trackPan[t] != 0f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                engine.trackPan[t] = v
            }
            2 -> {
                var g = ((faderBottom - e.y) / (faderBottom - faderTop) * maxGain).coerceIn(0f, maxGain)
                if (abs(g - 1f) < 0.04f) g = 1f
                if (g == 1f && engine.trackGain[t] != 1f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                engine.trackGain[t] = g
            }
        }
    }
}

/** Huit touches de hauteur fixes : un appui fait glisser la bande vers l'intervalle (glide = inertie du moteur). */
class CueColumn(ctx: Context, private val onCue: (Int) -> Unit) : View(ctx) {
    var cents = 0
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MONO_BOLD }
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val gap = Ui.dp(context, 2f)
        val h = (height - gap * (STEPS.size - 1)) / STEPS.size
        txt.textSize = Ui.dp(context, 9.5f)
        for ((i, st) in STEPS.withIndex()) {
            val top = i * (h + gap)
            r.set(1f, top + 1, width - 1f, top + h - 1)
            val on = cents == st * 100
            p.style = Paint.Style.FILL; p.color = if (on) Ui.AMBER else Ui.PANEL
            c.drawRoundRect(r, 5f, 5f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1f); p.color = Ui.TEXT
            c.drawRoundRect(r, 5f, 5f, p)
            txt.color = if (on) Ui.ON_ACCENT else Ui.TEXT
            c.drawText(if (st > 0) "+$st" else if (st < 0) "−${-st}" else "0", r.centerX(), r.centerY() + txt.textSize * 0.36f, txt)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val i = (e.y / height * STEPS.size).toInt().coerceIn(0, STEPS.size - 1)
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            cents = STEPS[i] * 100
            onCue(cents)
        }
        return true
    }

    companion object { val STEPS = intArrayOf(12, 10, 7, 5, 3, 0, -5, -12) }
}
