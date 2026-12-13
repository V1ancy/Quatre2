package app.quatre.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import app.quatre.audio.Clip
import app.quatre.audio.Dsp
import app.quatre.audio.Engine
import app.quatre.audio.Tape
import app.quatre.audio.TapeOps
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Vue « arrangeur » inspirée du mode bande de l'OP-1 :
 * la tête de lecture reste fixe, la bande défile dessous ; les blocs enregistrés
 * sont visibles par piste et se manipulent au doigt.
 *
 *  - glisser sur la bande : déplace la bande (scrub de position)
 *  - toucher un bloc : le sélectionne ; glisser un bloc sélectionné : le déplace (piste et temps)
 *  - pincer : zoom
 */
class ArrangerView(ctx: Context, private val engine: Engine) : View(ctx) {

    var selectedId: Long = -1
        private set
    var currentTrack = 0
        private set
    var snap = true
    var onSelectionChanged: ((Clip?) -> Unit)? = null
    var onTrackChanged: ((Int) -> Unit)? = null
    var onLoopChanged: (() -> Unit)? = null

    private var pxPerSec = Ui.dp(ctx, 70f)
    private val rulerH = Ui.dp(ctx, 16f)
    /** Zone de toucher de la règle, un peu plus haute que la règle dessinée. */
    private val rulerTouch = Ui.dp(ctx, 24f)
    private val peaksCache = HashMap<Int, FloatArray>()
    private val hop = 256

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.MONO; textSize = Ui.dp(ctx, 10f); letterSpacing = 0.04f }
    private val rect = RectF()

    private val playheadX get() = width * 0.35f
    private val framesPerPx: Double get() = engine.sampleRate / pxPerSec.toDouble()
    private fun laneH() = (height - rulerH) / Tape.TRACKS
    private fun xOf(frame: Double, pos: Double) = playheadX + ((frame - pos) / framesPerPx).toFloat()
    private fun frameAt(x: Float, pos: Double) = pos + (x - playheadX) * framesPerPx
    private fun laneAt(y: Float) = ((y - rulerH) / laneH()).toInt().coerceIn(0, Tape.TRACKS - 1)

    fun select(id: Long) {
        selectedId = id
        onSelectionChanged?.invoke(engine.tape.find(id))
        invalidate()
    }

    fun setTrack(t: Int) { currentTrack = t; onTrackChanged?.invoke(t); invalidate() }

    // ------------------------------------------------------------------ dessin
    override fun onDraw(c: Canvas) {
        val pos = engine.position
        val tape = engine.tape
        val lh = laneH()
        c.drawColor(Ui.BG)

        // pistes
        for (t in 0 until Tape.TRACKS) {
            val top = rulerH + t * lh
            fill.color = if (t == currentTrack) Ui.PANEL else Ui.PANEL2
            c.drawRect(0f, top + 1, width.toFloat(), top + lh - 1, fill)
            fill.color = Ui.TRACK[t]
            c.drawRect(0f, top + 1, Ui.dp(context, 3f), top + lh - 1, fill)
            if (engine.trackArmed[t]) {
                fill.color = Ui.RED
                c.drawCircle(Ui.dp(context, 10f), top + Ui.dp(context, 9f), Ui.dp(context, 3f), fill)
            }
        }

        // grille mesures / temps
        val fpb = engine.framesPerBeat
        val bpb = max(1, engine.beatsPerBar)
        val f0 = frameAt(0f, pos); val f1 = frameAt(width.toFloat(), pos)
        val beatPx = fpb / framesPerPx
        var b = floor(max(0.0, f0) / fpb).toLong()
        text.color = Ui.DIM
        while (b * fpb <= f1) {
            val x = xOf(b * fpb, pos)
            val isBar = b % bpb == 0L
            if (isBar || beatPx > Ui.dp(context, 8f)) {
                fill.color = if (isBar) Ui.LINE else 0x14000000
                c.drawRect(x, if (isBar) 0f else rulerH, x + 1, height.toFloat(), fill)
                if (isBar) c.drawText("${b / bpb + 1}", x + 4, rulerH * 0.7f, text)
            }
            b++
        }

        // zone boucle / punch (une seule zone, sur la règle)
        if (engine.loopEnd > engine.loopStart) {
            val a = xOf(engine.loopStart.toDouble(), pos); val e = xOf(engine.loopEnd.toDouble(), pos)
            val active = engine.loopOn || engine.punchOn
            fill.color = when {
                engine.punchOn -> Ui.withAlpha(Ui.RED, 0x12)
                engine.loopOn -> Ui.withAlpha(Ui.AMBER, 0x14)
                else -> 0
            }
            if (active) c.drawRect(a, rulerH, e, height.toFloat(), fill)
            val barTop = rulerH - Ui.dp(context, 6f)
            fill.color = if (active) Ui.AMBER else Ui.withAlpha(Ui.AMBER, 0x66)
            c.drawRect(a, barTop, e, rulerH - Ui.dp(context, 2f), fill)
            val hw = Ui.dp(context, 5f)
            for (x in floatArrayOf(a, e)) {
                rect.set(x - hw, Ui.dp(context, 3f), x + hw, rulerH)
                fill.color = Ui.AMBER; c.drawRoundRect(rect, 3f, 3f, fill)
                stroke.color = Ui.TEXT; stroke.strokeWidth = 1f; c.drawRoundRect(rect, 3f, 3f, stroke)
            }
        }

        // blocs
        val pv = resizePreview
        for (lane in tape.byTrack) for (clip in lane) {
            if ((dragging || pv != null) && clip.id == selectedId) continue
            drawClip(c, clip, clip.start.toDouble(), clip.track, pos, clip.id == selectedId, 255)
        }
        if (pv != null) {
            drawClip(c, pv, pv.start.toDouble(), pv.track, pos, true, 230)
            val top = rulerH + pv.track * lh
            text.color = Ui.TEXT
            val lbl = when (mode) {
                Mode.RESIZE -> stretchLabel(pv)
                Mode.TRIM_L, Mode.TRIM_R -> String.format("%.2f s", pv.length / engine.sampleRate.toDouble())
                else -> ""
            }
            if (lbl.isNotEmpty()) c.drawText(lbl, max(4f, xOf(pv.start.toDouble(), pos) + 6), top + lh - Ui.dp(context, 8f), text)
        }
        // bloc en cours de déplacement
        if (dragging) tape.find(selectedId)?.let { cl ->
            drawClip(c, cl, dragStart.toDouble(), dragLane, pos, true, 200)
        }

        // prises en cours d'enregistrement
        for (t in 0 until Tape.TRACKS) {
            val tk = engine.liveTakes[t] ?: continue
            val head = tk.startPos - tk.compensation * tk.rate
            val ext = tk.frames * abs(tk.rate)
            val s = if (tk.rate > 0) head else head - ext
            val top = rulerH + t * lh
            rect.set(xOf(s, pos), top + 3, xOf(s + ext, pos), top + lh - 3)
            fill.color = Ui.withAlpha(Ui.RED, 0x88)
            c.drawRoundRect(rect, 6f, 6f, fill)
        }

        // tête de lecture
        fill.color = if (engine.recordEnabled) Ui.RED else Ui.AMBER
        c.drawRect(playheadX - 1, 0f, playheadX + 1, height.toFloat(), fill)
        val tri = Ui.dp(context, 6f)
        c.drawCircle(playheadX, rulerH * 0.5f, tri * 0.7f, fill)
    }

    private fun drawClip(c: Canvas, clip: Clip, start: Double, lane: Int, pos: Double, selected: Boolean, alpha: Int) {
        val lh = laneH()
        val top = rulerH + lane * lh + 3
        val bottom = rulerH + (lane + 1) * lh - 3
        val x0 = xOf(start, pos); val x1 = xOf(start + clip.length, pos)
        if (x1 < 0 || x0 > width) return
        val col = Ui.TRACK[clip.track]
        rect.set(x0, top, x1, bottom)
        fill.color = col; fill.alpha = (alpha * 0.14f).toInt()
        c.drawRoundRect(rect, 3f, 3f, fill)

        // forme d'onde
        val buf = engine.buffers[clip.bufferId]
        if (buf != null) {
            val pk = peaksCache.getOrPut(clip.bufferId) { Dsp.peaks(buf, hop) }
            val mid = (top + bottom) / 2; val half = (bottom - top) / 2 - 2
            fill.color = col; fill.alpha = alpha
            val xs = max(x0, 0f).toInt(); val xe = min(x1, width.toFloat()).toInt()
            val fpp = framesPerPx
            var x = xs
            while (x < xe) {
                val l0 = (x - x0) * fpp; val l1 = l0 + fpp
                val a = clip.bufferPos(l0); val bb = clip.bufferPos(min(l1, clip.length.toDouble()))
                val i0 = (min(a, bb) / hop).toInt().coerceIn(0, pk.size - 1)
                val i1 = (max(a, bb) / hop).toInt().coerceIn(i0, pk.size - 1)
                var m = 0f
                for (i in i0..i1) m = max(m, pk[i])
                val h = min(1f, m * clip.gain) * half
                c.drawRect(x.toFloat(), mid - h, x + 1f, mid + h + 1, fill)
                x++
            }
        }
        // fondus et crossfades : rampes dessinées dans le bloc
        run {
            stroke.color = col; stroke.strokeWidth = Ui.dp(context, 1f); stroke.alpha = alpha
            val fpp = framesPerPx
            if (clip.xfIn > 0) { val h = (clip.xfIn / 2 / fpp).toFloat(); c.drawLine(x0 - h, bottom, x0 + h, top, stroke) }
            else if (clip.fadeIn > 0) c.drawLine(x0, bottom, x0 + (clip.fadeIn / fpp).toFloat(), top, stroke)
            if (clip.xfOut > 0) { val h = (clip.xfOut / 2 / fpp).toFloat(); c.drawLine(x1 - h, top, x1 + h, bottom, stroke) }
            else if (clip.fadeOut > 0) c.drawLine(x1 - (clip.fadeOut / fpp).toFloat(), top, x1, bottom, stroke)
        }
        stroke.color = if (selected) Ui.AMBER else col
        stroke.strokeWidth = if (selected) Ui.dp(context, 2f) else 1f
        stroke.alpha = alpha
        c.drawRoundRect(rect, 6f, 6f, stroke)
        if (selected) {
            fill.color = Ui.AMBER; fill.alpha = alpha
            val hw = Ui.dp(context, 3.5f)
            val h = bottom - top
            // poignées de rognage sur les deux bords (moitié basse)
            rect.set(x0 - hw, top + h * 0.40f, x0 + hw, bottom - h * 0.12f); c.drawRoundRect(rect, hw, hw, fill)
            rect.set(x1 - hw, top + h * 0.40f, x1 + hw, bottom - h * 0.12f); c.drawRoundRect(rect, hw, hw, fill)
            // onglet d'étirement dans le coin haut droit
            val tw = Ui.dp(context, 14f); val th = min(Ui.dp(context, 12f), h * 0.3f)
            rect.set(x1 - tw, top, x1, top + th); c.drawRoundRect(rect, 3f, 3f, fill)
            stroke.color = Ui.PANEL; stroke.strokeWidth = Ui.dp(context, 1.2f); stroke.alpha = alpha
            val my = top + th / 2
            c.drawLine(x1 - tw + 3, my, x1 - 3, my, stroke)
            c.drawLine(x1 - 6, my - 3, x1 - 3, my, stroke); c.drawLine(x1 - 6, my + 3, x1 - 3, my, stroke)
        }
        val tag = when {
            clip.mode == Clip.MODE_GRAIN -> "≈"
            Math.abs(clip.stretch - 1) > 1e-3 -> "×"
            else -> ""
        }
        if (tag.isNotEmpty()) {
            text.color = col; text.alpha = alpha
            c.drawText(tag, max(x0, 0f) + Ui.dp(context, 16f), top + text.textSize + 2, text)
        }
        if (clip.reversed) {
            text.color = col; text.alpha = alpha
            c.drawText("◀", max(x0, 0f) + 4, top + text.textSize + 2, text)
        }
        fill.alpha = 255; text.alpha = 255; stroke.alpha = 255
    }

    // ------------------------------------------------------------------ gestes
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            // amplifié : un pincement couvre une grande plage de zoom
            val f = Math.pow(d.scaleFactor.toDouble(), 2.6).toFloat()
            pxPerSec = (pxPerSec * f).coerceIn(Ui.dp(context, 2f), Ui.dp(context, 1500f))
            zoomSaved = -1f
            invalidate(); return true
        }
    })

    private enum class Mode { NONE, PENDING, SCROLL, DRAG, RESIZE, SCALE, LOOP_NEW, LOOP_EDGE, TRIM_L, TRIM_R, LONG, SLIP }
    private var mode = Mode.NONE
    private var downX = 0f; private var downY = 0f
    private var downPos = 0.0
    private var hit: Clip? = null
    private var dragging = false
    private var dragStart = 0L
    private var dragLane = 0
    private var resizePreview: Clip? = null
    private var loopAnchor = 0L
    private var loopEdgeStart = true
    private var loopMoved = false
    private var zoomSaved = -1f

    /** Aimante une position aux temps (si magnétisme) et aux bords des blocs proches. */
    private fun snapFrame(f: Double): Long {
        val tolF = Ui.dp(context, 12f) * framesPerPx
        var best = f; var bestD = tolF
        for (c in engine.tape.clips) for (edge in longArrayOf(c.start, c.end)) {
            val d = abs(edge - f); if (d < bestD) { bestD = d; best = edge.toDouble() }
        }
        if (best == f && snap) { val fpb = engine.framesPerBeat; best = Math.round(f / fpb) * fpb }
        return max(0.0, best).roundToLong()
    }

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (e.y < rulerTouch) return false
            toggleZoomFit(); return true
        }
        /** Appui long sur un bloc : on l'écoute seul ; si on glisse ensuite, l'audio se déplace dans le bloc. */
        override fun onLongPress(e: MotionEvent) {
            if (e.y < rulerTouch || dragging || mode == Mode.SCROLL || mode == Mode.SCALE) return
            val c = clipAt(e.x, e.y, engine.position) ?: return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            select(c.id)
            hit = c; mode = Mode.LONG
            downX = e.x; downY = e.y
            engine.audition(c)
        }
    })

    /** Double-tap : vue d'ensemble de toute la bande ↔ retour au zoom précédent. */
    private fun toggleZoomFit() {
        if (zoomSaved > 0) { pxPerSec = zoomSaved; zoomSaved = -1f; invalidate(); return }
        val sr = engine.sampleRate.toDouble()
        val len = max(engine.tape.length.toDouble(), engine.position) + sr
        val posS = engine.position / sr; val restS = (len - engine.position) / sr
        val left = if (posS > 0.01) width * 0.33 / posS else Double.MAX_VALUE
        val right = width * 0.62 / max(0.5, restS)
        val fit = minOf(left, right).toFloat().coerceIn(Ui.dp(context, 2f), Ui.dp(context, 1500f))
        zoomSaved = pxPerSec
        pxPerSec = fit
        invalidate()
    }

    fun stretchLabel(c: Clip): String =
        if (c.mode == Clip.MODE_GRAIN) String.format("durée %d %%   pitch %+.1f st", Math.round(100 / c.stretch), c.pitch)
        else String.format("×%.2f   %+.1f st", c.stretch, 12 * Math.log(c.stretch) / Math.log(2.0))

    /** Poignées du bloc sélectionné : étirement (coin haut droit), rognage gauche / droit (bords). */
    private fun handleAt(x: Float, y: Float, pos: Double): Pair<Mode, Clip>? {
        val c = engine.tape.find(selectedId) ?: return null
        if (y < rulerH || laneAt(y) != c.track) return null
        val top = rulerH + c.track * laneH()
        val x0 = xOf(c.start.toDouble(), pos); val x1 = xOf(c.end.toDouble(), pos)
        val tol = Ui.dp(context, 18f)
        val upper = y < top + laneH() * 0.38f
        return when {
            upper && x > x1 - Ui.dp(context, 24f) && x < x1 + tol -> Mode.RESIZE to c
            abs(x - x1) < tol -> Mode.TRIM_R to c
            abs(x - x0) < tol -> Mode.TRIM_L to c
            else -> null
        }
    }

    private fun clipAt(x: Float, y: Float, pos: Double): Clip? {
        if (y < rulerH) return null
        val lane = laneAt(y)
        val f = frameAt(x, pos)
        return engine.tape.byTrack[lane].firstOrNull { f >= it.start && f < it.end }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        taps.onTouchEvent(e)
        if (e.pointerCount > 1) { engine.scrubbing = false }
        if (e.pointerCount > 1) { mode = Mode.SCALE; dragging = false; resizePreview = null; return true }
        val pos = engine.position
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (engine.auditioning) engine.audition(null)      // un nouveau toucher coupe l'écoute
                downX = e.x; downY = e.y; downPos = pos
                loopMoved = false
                if (e.y < rulerTouch) {
                    // règle : poignées de la zone, ou nouvelle zone
                    val tol = Ui.dp(context, 18f)
                    val hasLoop = engine.loopEnd > engine.loopStart
                    val xa = xOf(engine.loopStart.toDouble(), pos); val xb = xOf(engine.loopEnd.toDouble(), pos)
                    if (hasLoop && (abs(e.x - xa) < tol || abs(e.x - xb) < tol)) {
                        mode = Mode.LOOP_EDGE; loopEdgeStart = abs(e.x - xa) <= abs(e.x - xb)
                    } else {
                        mode = Mode.LOOP_NEW; loopAnchor = snapFrame(frameAt(e.x, pos))
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                val handle = handleAt(e.x, e.y, pos)
                hit = handle?.second ?: clipAt(e.x, e.y, pos)
                mode = when {
                    handle != null -> handle.first
                    hit != null && hit!!.id == selectedId -> Mode.DRAG
                    else -> Mode.PENDING
                }
                dragStart = hit?.start ?: 0; dragLane = hit?.track ?: 0
                if (e.y >= rulerH) setTrack(laneAt(e.y))
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX; val dy = e.y - downY
                when (mode) {
                    Mode.PENDING -> if (abs(dx) > slop || abs(dy) > slop) {
                        mode = Mode.SCROLL
                        engine.scrubTarget = downPos; engine.scrubbing = true
                    }
                    Mode.SCROLL -> engine.scrubTarget = max(0.0, downPos - dx * framesPerPx)
                    Mode.LOOP_NEW -> if (loopMoved || abs(dx) > slop) {
                        loopMoved = true
                        val f = snapFrame(frameAt(e.x, pos))
                        engine.loopStart = minOf(loopAnchor, f); engine.loopEnd = max(loopAnchor, f)
                        invalidate()
                    }
                    Mode.LOOP_EDGE -> {
                        loopMoved = true
                        val f = snapFrame(frameAt(e.x, pos))
                        if (loopEdgeStart) engine.loopStart = f else engine.loopEnd = f
                        if (engine.loopEnd < engine.loopStart) {
                            val t = engine.loopStart; engine.loopStart = engine.loopEnd; engine.loopEnd = t
                            loopEdgeStart = !loopEdgeStart
                        }
                        invalidate()
                    }
                    Mode.TRIM_L, Mode.TRIM_R -> {
                        val c = hit ?: return true
                        val buf = engine.buffers[c.bufferId] ?: return true
                        val f = snapFrame(frameAt(e.x, pos))
                        val pv = if (mode == Mode.TRIM_L) c.trimmed(minOf(f, c.end - 64), c.end, buf.size)
                                 else c.trimmed(c.start, max(f, c.start + 64), buf.size)
                        if (resizePreview?.length != pv.length) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        resizePreview = pv
                        invalidate()
                    }
                    Mode.LONG -> if (abs(dx) > slop) { mode = Mode.SLIP; engine.audition(null) }
                    Mode.SLIP -> {
                        val c = hit ?: return true
                        val buf = engine.buffers[c.bufferId] ?: return true
                        resizePreview = c.slipped(dx * framesPerPx, buf.size)
                        invalidate()
                    }
                    Mode.RESIZE -> {
                        val c = hit ?: return true
                        var endF = c.end + dx * framesPerPx
                        if (snap) { val fpb = engine.framesPerBeat; endF = Math.round(endF / fpb) * fpb }
                        val nl = (endF - c.start).toLong().coerceAtLeast(64L)
                        val pv = c.withLength(nl)
                        if (resizePreview?.length != pv.length) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        resizePreview = pv
                        invalidate()
                    }
                    Mode.DRAG -> {
                        val c = hit ?: return true
                        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                        if (dragging) {
                            var ns = max(0.0, c.start + dx * framesPerPx)
                            if (snap) { val fpb = engine.framesPerBeat; ns = Math.round(ns / fpb) * fpb }
                            val nl = laneAt(e.y)
                            if (ns.roundToLong() != dragStart || nl != dragLane) {
                                if (nl != dragLane) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                dragStart = ns.roundToLong(); dragLane = nl
                            }
                            invalidate()
                        }
                    }
                    else -> {}
                }
            }
            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.PENDING -> select(hit?.id ?: -1)
                    Mode.LOOP_NEW -> if (!loopMoved) engine.seek(snapFrame(frameAt(e.x, pos)).toDouble())
                        else onLoopChanged?.invoke()
                    Mode.LOOP_EDGE -> onLoopChanged?.invoke()
                    Mode.RESIZE, Mode.TRIM_L, Mode.TRIM_R -> {
                        val pv = resizePreview
                        if (pv != null && (pv.length != hit?.length || pv.start != hit?.start)) {
                            engine.edit { TapeOps.place(it, pv, engine.newClipId) }
                            select(pv.id)
                        }
                    }
                    Mode.SLIP -> {
                        val pv = resizePreview
                        if (pv != null && pv.offset != hit?.offset) {
                            engine.edit { TapeOps.replace(it, pv) }
                            engine.audition(pv)       // on réécoute le résultat
                        }
                    }
                    Mode.DRAG -> if (dragging) {
                        val c = hit
                        if (c != null && (dragStart != c.start || dragLane != c.track)) {
                            val moved = c.copy(start = dragStart, track = dragLane)
                            engine.edit { TapeOps.place(it, moved, engine.newClipId) }
                            setTrack(dragLane)
                            select(moved.id)
                        }
                    }
                    else -> {}
                }
                engine.scrubbing = false
                dragging = false; resizePreview = null; mode = Mode.NONE; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { engine.scrubbing = false; dragging = false; resizePreview = null; mode = Mode.NONE; invalidate() }
        }
        return true
    }

    /** Appelé quand la bande change (vide le cache des buffers disparus). */
    fun tapeChanged() {
        val alive = engine.buffers.keys
        peaksCache.keys.retainAll(alive)
        if (selectedId >= 0 && engine.tape.find(selectedId) == null) select(-1)
        invalidate()
    }
}
