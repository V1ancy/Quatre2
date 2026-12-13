package app.quatre.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import app.quatre.audio.Dsp
import app.quatre.audio.Engine
import app.quatre.audio.Pad
import app.quatre.audio.PerfFx
import kotlin.math.abs
import android.graphics.Path
import kotlin.math.max
import kotlin.math.min

/**
 * Onglet PERFORM : 12 pads (4 × 3), multi-doigts.
 * Blanc = sample, noir = effet (la position du doigt sur le pad dose l'effet), pointillé = vide.
 * En mode ÉDITER, toucher un pad le sélectionne sans le jouer ; ses réglages s'affichent dessous.
 */
class PerformView(ctx: Context, private val engine: Engine) : View(ctx) {
    var onSelect: ((Int) -> Unit)? = null
    /** Jeu : toucher un pad vide demande à l'éditer. */
    var onEditRequest: ((Int) -> Unit)? = null
    var editMode = false
        set(v) { field = v; invalidate() }
    var selectedPad = 0
        set(v) { field = v; invalidate() }
    private val pe get() = engine.pads
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.MONO_BOLD; letterSpacing = 0.03f }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = Ui.dp(ctx, 1f); color = Ui.DIM
        pathEffect = DashPathEffect(floatArrayOf(Ui.dp(ctx, 4f), Ui.dp(ctx, 3f)), 0f)
    }
    private val r = RectF()
    private val peaks = HashMap<Int, FloatArray>()
    private val cols = 4; private val rows = 3
    private val gap get() = Ui.dp(context, 4f)
    private val hintH get() = Ui.dp(context, 12f)

    private fun cell(i: Int, out: RectF) {
        val cw = (width - gap * (cols - 1)) / cols
        val ch = (height - hintH - gap * (rows - 1)) / rows
        val c = i % cols; val rr = i / cols
        out.set(c * (cw + gap), hintH + rr * (ch + gap), c * (cw + gap) + cw, hintH + rr * (ch + gap) + ch)
    }

    private fun padAt(x: Float, y: Float): Int {
        for (i in 0 until Pad.COUNT) { cell(i, r); if (r.contains(x, y)) return i }
        return -1
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Ui.BG)
        txt.textSize = Ui.dp(context, 7.5f); txt.color = Ui.DIM
        txt.textAlign = Paint.Align.LEFT
        c.drawText(if (editMode) "touche un pad pour le régler (il ne joue pas) · ▶ pour écouter" else "blanc = sample · noir = effet · ↻ = tap marche / arrêt · vide = régler", 0f, hintH - Ui.dp(context, 3f), txt)
        txt.textAlign = Paint.Align.LEFT
        val pads = pe.pads
        val rad = Ui.dp(context, 6f)
        for (i in 0 until Pad.COUNT) {
            cell(i, r)
            val pad = pads[i]
            val held = pe.held[i]
            when (pad.type) {
                Pad.EMPTY -> {
                    r.inset(1f, 1f); c.drawRoundRect(r, rad, rad, dash)
                    txt.color = Ui.DIM; txt.textSize = Ui.dp(context, 8f)
                    c.drawText("${i + 1} · vide", r.left + Ui.dp(context, 5f), r.top + Ui.dp(context, 12f), txt)
                }
                Pad.SAMPLE -> {
                    val recording = pe.recordingPad == i
                    val lit = (held || pe.playing[i] || pe.latched[i]) && !recording
                    p.style = Paint.Style.FILL
                    p.color = when { recording -> Ui.RED; lit -> Ui.AMBER; else -> Ui.PANEL }
                    c.drawRoundRect(r, rad, rad, p)
                    p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1f); p.color = Ui.TEXT
                    c.drawRoundRect(r, rad, rad, p)
                    val fg = if (lit || recording) Ui.ON_ACCENT else Ui.TEXT
                    txt.color = fg; txt.textSize = Ui.dp(context, 8.5f)
                    val label = when {
                        recording -> "● ENREG…"
                        pad.recordArmed -> "● TENIR = ENREG."
                        else -> pad.name.ifBlank { "PAD ${i + 1}" }
                    }
                    c.drawText(label.take(12).uppercase(), r.left + Ui.dp(context, 5f), r.top + Ui.dp(context, 12f), txt)
                    if (!pad.recordArmed && pad.length > 0) drawWave(c, pad, r, if (lit) Ui.ON_ACCENT else Ui.TRACK[(i / cols + 1) % 4].let { if (it == Ui.TEXT) Ui.TEXT else it })
                    // badges
                    val badges = ArrayList<String>()
                    if (pad.mode == Pad.LOOP) badges.add("↻")
                    if (pad.mode == Pad.ONE_SHOT) badges.add("1×")
                    if (pad.repeat > 0) badges.add("1/${pad.repeat}")
                    if (pad.reversed) badges.add("◀")
                    if (pad.pitch != 0) badges.add(if (pad.pitch > 0) "+${pad.pitch}" else "${pad.pitch}")
                    txt.textSize = Ui.dp(context, 7f)
                    var bx = r.left + Ui.dp(context, 5f)
                    for (b in badges) {
                        val tw = txt.measureText(b)
                        c.drawText(b, bx, r.bottom - Ui.dp(context, 5f), txt)
                        bx += tw + Ui.dp(context, 6f)
                    }
                }
                Pad.EFFECT -> {
                    p.style = Paint.Style.FILL; p.color = if (held) Ui.AMBER else Ui.TEXT
                    c.drawRoundRect(r, rad, rad, p)
                    txt.color = if (held) Ui.TEXT else Ui.AMBER; txt.textSize = Ui.dp(context, 9f)
                    c.drawText(PerfFx.NAMES[pad.fx], r.left + Ui.dp(context, 5f), r.top + Ui.dp(context, 13f), txt)
                    txt.color = if (held) Ui.TEXT else Ui.LINE; txt.textSize = Ui.dp(context, 6.5f)
                    c.drawText(PerfFx.HINTS[pad.fx], r.left + Ui.dp(context, 5f), r.bottom - Ui.dp(context, 5f), txt)
                    if (held) {
                        // position du doigt
                        val fx = r.left + pe.px[i] * r.width(); val fy = r.top + pe.py[i] * r.height()
                        p.color = Ui.PANEL; c.drawCircle(fx, fy, Ui.dp(context, 6f), p)
                    }
                }
            }
            if (editMode && i == selectedPad) {
                cell(i, r); r.inset(-Ui.dp(context, 1.5f), -Ui.dp(context, 1.5f))
                p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 3f); p.color = Ui.AMBER
                c.drawRoundRect(r, rad, rad, p)
            }
        }
    }

    private fun drawWave(c: Canvas, pad: Pad, cellR: RectF, color: Int) {
        val buf = engine.buffers[pad.bufferId] ?: return
        val hop = 256
        val pk = peaks.getOrPut(pad.bufferId) { Dsp.peaks(buf, hop) }
        val x0 = cellR.left + Ui.dp(context, 5f); val x1 = cellR.right - Ui.dp(context, 5f)
        val mid = cellR.centerY() + Ui.dp(context, 2f); val half = cellR.height() * 0.18f
        p.style = Paint.Style.FILL; p.color = color
        val n = (x1 - x0).toInt().coerceAtLeast(1)
        for (k in 0 until n) {
            val a = pad.offset + pad.length * k / n; val b = pad.offset + pad.length * (k + 1) / n
            val i0 = (a / hop).toInt().coerceIn(0, pk.size - 1); val i1 = (b / hop).toInt().coerceIn(i0, pk.size - 1)
            var m = 0f; for (q in i0..i1) m = max(m, pk[q])
            val idx = if (pad.reversed) n - 1 - k else k
            val h = min(1f, m) * half + 0.5f
            c.drawRect(x0 + idx, mid - h, x0 + idx + 1, mid + h, p)
        }
    }

    fun invalidatePeaks() { peaks.clear(); invalidate() }

    // ------------------------------------------------------------------ multi-doigts
    private val pointerPad = HashMap<Int, Int>()
    private fun rel(i: Int, x: Float, y: Float): Pair<Float, Float> {
        cell(i, r)
        return ((x - r.left) / r.width()).coerceIn(0f, 1f) to ((y - r.top) / r.height()).coerceIn(0f, 1f)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                val x = e.getX(idx); val y = e.getY(idx)
                val i = padAt(x, y)
                if (i >= 0) {
                    val pad = pe.pads[i]
                    if (editMode) {
                        // ÉDITER : toucher un pad le sélectionne, sans le jouer (l'écoute se fait avec ▶ dans l'éditeur).
                        // Seule exception : un pad armé, qu'on tient pour enregistrer.
                        if (i != selectedPad) { selectedPad = i; onSelect?.invoke(i) }
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        if (pad.type == Pad.SAMPLE && pad.recordArmed) {
                            pointerPad[e.getPointerId(idx)] = i
                            val (rx, ry) = rel(i, x, y); pe.down(i, rx, ry)
                        }
                    } else if (pad.type == Pad.EMPTY) {
                        // jeu : un pad vide ouvre directement son réglage
                        onEditRequest?.invoke(i)
                    } else {
                        pointerPad[e.getPointerId(idx)] = i
                        val (rx, ry) = rel(i, x, y)
                        pe.down(i, rx, ry)
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (k in 0 until e.pointerCount) {
                    val i = pointerPad[e.getPointerId(k)] ?: continue
                    val (rx, ry) = rel(i, e.getX(k), e.getY(k))
                    pe.move(i, rx, ry)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                pointerPad.remove(id)?.let { i ->
                    if (!pointerPad.containsValue(i)) pe.up(i)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                for (i in pointerPad.values) pe.up(i)
                pointerPad.clear()
            }
        }
        invalidate()
        return true
    }
}

/**
 * Éditeur d'un pad sample, deux modes :
 *  - DÉBUT / FIN : tout le son source, la partie jouée en orange, poignées [ ] ; glisser dans l'orange la déplace ;
 *    double-tap = zoom ; toucher la bande du haut = écouter.
 *  - TRANCHES (façon MPC) : la partie jouée seule ; tap = poser une marque, glisser une marque = la déplacer,
 *    la tirer hors du cadre = l'effacer ; toucher un numéro dans la bande du haut = écouter la tranche.
 */
class PadWaveView(ctx: Context, private val engine: Engine) : View(ctx) {
    var padIndex = 0
        set(v) { field = v; zoomed = false; invalidate() }
    var onChange: ((Long, Long) -> Unit)? = null
    var sliceMode = false
        set(v) { field = v; drag = 0; dragMark = -1; invalidate() }
    /** Marques de tranches, en position absolue dans le son source (triées). */
    var marks: MutableList<Long> = ArrayList()
    var onMarksChanged: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.MONO_BOLD; textSize = Ui.dp(ctx, 8f) }
    private var cache: Pair<Int, FloatArray>? = null
    private val hop = 128
    private var zoomed = false
    private var w0 = 0.0; private var w1 = 1.0          // fenêtre affichée, en échantillons
    private val handleH get() = if (sliceMode) Ui.dp(context, 4f) else Ui.dp(context, 14f)
    private val topH get() = Ui.dp(context, 20f)
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop

    private fun pad() = engine.pads.pads[padIndex]
    private fun bufLen(): Int = engine.buffers[pad().bufferId]?.size ?: 0

    private fun window() {
        val n = bufLen().toDouble(); val pd = pad()
        if (sliceMode && pd.length > 0) { w0 = pd.offset.toDouble(); w1 = (pd.offset + pd.length).toDouble() }
        else if (zoomed && pd.length > 0) {
            val m = pd.length * 0.5
            w0 = max(0.0, pd.offset - m); w1 = min(n, pd.offset + pd.length + m)
        } else { w0 = 0.0; w1 = max(1.0, n) }
        if (w1 - w0 < 64) w1 = w0 + 64
    }
    private fun xOf(s: Double) = ((s - w0) / (w1 - w0) * width).toFloat()
    private fun sOf(x: Float) = w0 + x / width.toDouble() * (w1 - w0)

    /** Bornes des tranches : début de la région, marques, fin. */
    fun bounds(): List<Long> {
        val pd = pad()
        val a = pd.offset; val b = pd.offset + pd.length
        return listOf(a) + marks.filter { it > a + 64 && it < b - 64 }.sorted() + listOf(b)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Ui.BG)
        val pd = pad(); val buf = engine.buffers[pd.bufferId]
        if (buf == null || pd.length <= 0) {
            txt.color = Ui.DIM; txt.textAlign = Paint.Align.CENTER
            c.drawText("pas de son sur ce pad", width / 2f, height / 2f, txt); txt.textAlign = Paint.Align.LEFT
            return
        }
        window()
        val pk = cache?.takeIf { it.first == pd.bufferId }?.second ?: Dsp.peaks(buf, hop).also { cache = pd.bufferId to it }
        val waveTop = topH; val waveBot = height - handleH
        val mid = (waveTop + waveBot) / 2; val half = (waveBot - waveTop) / 2 - 1
        val xa = xOf(pd.offset.toDouble()); val xb = xOf((pd.offset + pd.length).toDouble())
        p.style = Paint.Style.FILL
        // bande du haut (zone d'écoute)
        p.color = Ui.PANEL; c.drawRect(0f, 0f, width.toFloat(), topH - Ui.dp(context, 2f), p)
        if (!sliceMode) {
            p.color = (Ui.AMBER and 0x00FFFFFF) or 0x26000000
            c.drawRect(xa, waveTop, xb, waveBot, p)
        }
        for (x in 0 until width) {
            val a = sOf(x.toFloat()); val b = sOf(x + 1f)
            val i0 = (a / hop).toInt().coerceIn(0, pk.size - 1); val i1 = (b / hop).toInt().coerceIn(i0, pk.size - 1)
            var m = 0f; for (q in i0..i1) m = max(m, pk[q])
            val h = min(1f, m) * half + 0.5f
            p.color = if (sliceMode || (x >= xa && x <= xb)) Ui.AMBER else Ui.DIM
            c.drawRect(x.toFloat(), mid - h, x + 1f, mid + h, p)
        }
        txt.textSize = Ui.dp(context, 8f)
        if (sliceMode) {
            val bs = bounds()
            val pv = engine.pads
            val pvAbs = if (pv.previewOn && pv.previewHead >= 0) pv.previewStart + pv.previewHead else -1L
            for (k in 0 until bs.size - 1) {
                val sx = xOf(bs[k].toDouble()); val ex = xOf(bs[k + 1].toDouble())
                val on = pvAbs >= bs[k] && pvAbs < bs[k + 1]
                if (on) { p.color = Ui.AMBER; c.drawRect(sx, 0f, ex, topH - Ui.dp(context, 2f), p) }
                txt.color = if (on) Ui.ON_ACCENT else Ui.TEXT; txt.textAlign = Paint.Align.CENTER
                if (ex - sx > Ui.dp(context, 10f)) c.drawText("${k + 1}", (sx + ex) / 2, topH - Ui.dp(context, 7f), txt)
            }
            // marques
            val sorted = marks.withIndex().sortedBy { it.value }
            for ((idx, m) in sorted) {
                val mx = xOf(m.toDouble())
                val deleting = idx == dragMark && outside
                p.color = if (deleting) Ui.DIM else Ui.TEXT
                c.drawRect(mx - Ui.dp(context, 1f), 0f, mx + Ui.dp(context, 1f), height.toFloat(), p)
            }
            if (dragMark >= 0 && outside) {
                txt.color = Ui.RED; txt.textAlign = Paint.Align.CENTER
                c.drawText("lâcher = effacer", width / 2f, mid, txt)
            }
            if (marks.isEmpty()) {
                txt.color = Ui.DIM; txt.textAlign = Paint.Align.CENTER
                c.drawText("tap = marque · AUTO = attaques", width / 2f, waveBot - Ui.dp(context, 4f), txt)
            }
            if (pvAbs >= 0) { val xp = xOf(pvAbs.toDouble()); p.color = Ui.RED; c.drawRect(xp - 1, waveTop, xp + 1, waveBot, p) }
            txt.textAlign = Paint.Align.LEFT
            return
        }
        // poignées
        p.color = Ui.AMBER
        val hw = Ui.dp(context, 2f); val tab = Ui.dp(context, 9f)
        c.drawRect(xa - hw / 2, waveTop, xa + hw / 2, waveBot, p)
        c.drawRect(xb - hw / 2, waveTop, xb + hw / 2, waveBot, p)
        val rr = RectF(xa - tab, waveBot, xa + tab, height.toFloat()); c.drawRoundRect(rr, 4f, 4f, p)
        rr.set(xb - tab, waveBot, xb + tab, height.toFloat()); c.drawRoundRect(rr, 4f, 4f, p)
        txt.color = Ui.ON_ACCENT; txt.textAlign = Paint.Align.CENTER; txt.textSize = Ui.dp(context, 7f)
        c.drawText("[", xa, height - Ui.dp(context, 4f), txt); c.drawText("]", xb, height - Ui.dp(context, 4f), txt)
        // tête de lecture (pad joué ou écoute)
        val pv = engine.pads
        val head = when {
            pv.previewOn && pv.previewHead >= 0 -> (pv.previewStart + pv.previewHead).toDouble()
            pv.playing[padIndex] -> { val ph = pv.playPos(padIndex); pd.offset + (if (pd.reversed) pd.length - ph else ph) }
            else -> -1.0
        }
        if (head >= 0) { val xp = xOf(head); p.color = Ui.TEXT; c.drawRect(xp - 1, waveTop, xp + 1, waveBot, p) }
        // temps
        val sr = engine.sampleRate.toDouble()
        txt.color = Ui.DIM; txt.textSize = Ui.dp(context, 8f); txt.textAlign = Paint.Align.LEFT
        c.drawText(if (zoomed) "▶ touche ici · double-tap = tout" else "▶ touche ici · double-tap = zoom", Ui.dp(context, 4f), topH - Ui.dp(context, 7f), txt)
        txt.textAlign = Paint.Align.RIGHT; txt.color = Ui.TEXT
        c.drawText("${"%.2f".format(pd.length / sr)} s", width - Ui.dp(context, 4f), topH - Ui.dp(context, 7f), txt)
        txt.textAlign = Paint.Align.LEFT
    }

    private var drag = 0      // 1 début, 2 fin, 3 déplacer
    private var grabS = 0.0; private var grabOff = 0L
    private var lastTap = 0L
    private var dragMark = -1
    private var outside = false
    private var downX = 0f; private var downY = 0f; private var moved = false

    private fun audition(a: Long, b: Long) {
        val pd = pad()
        engine.pads.preview(pd.bufferId, a, b - a, pd.reversed, pd.pitch)
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        val pd = pad(); val n = bufLen().toLong()
        if (n == 0L || pd.length <= 0) return true
        window()
        if (sliceMode) return sliceTouch(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (e.y < topH) { drag = 0; audition(pd.offset, pd.offset + pd.length); return true }
                val now = System.currentTimeMillis()
                if (now - lastTap < 280) { zoomed = !zoomed; lastTap = 0; drag = 0; invalidate(); return true }
                lastTap = now
                val xa = xOf(pd.offset.toDouble()); val xb = xOf((pd.offset + pd.length).toDouble())
                val tol = Ui.dp(context, 18f)
                drag = when {
                    abs(e.x - xa) < tol && abs(e.x - xa) <= abs(e.x - xb) -> 1
                    abs(e.x - xb) < tol -> 2
                    e.x > xa && e.x < xb -> 3
                    e.x < xa -> 1
                    else -> 2
                }
                grabS = sOf(e.x); grabOff = pd.offset
                if (drag != 3) apply(e.x)
            }
            MotionEvent.ACTION_MOVE -> if (drag != 0) apply(e.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drag = 0
        }
        return true
    }

    private fun sliceTouch(e: MotionEvent): Boolean {
        val pd = pad()
        val a = pd.offset; val b = pd.offset + pd.length
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moved = false; outside = false; dragMark = -1
                if (e.y < topH) {
                    // écoute de la tranche touchée
                    val s = sOf(e.x).toLong(); val bs = bounds()
                    for (k in 0 until bs.size - 1) if (s >= bs[k] && s < bs[k + 1]) { audition(bs[k], bs[k + 1]); break }
                    return true
                }
                val tol = Ui.dp(context, 16f)
                var best = -1; var bd = Float.MAX_VALUE
                marks.forEachIndexed { k, m -> val d = abs(xOf(m.toDouble()) - e.x); if (d < tol && d < bd) { bd = d; best = k } }
                dragMark = best
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) moved = true
                if (dragMark >= 0) {
                    val far = Ui.dp(context, 36f)
                    outside = e.y < -far || e.y > height + far
                    marks[dragMark] = sOf(e.x.coerceIn(0f, width.toFloat())).toLong().coerceIn(a + 64, b - 64)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragMark >= 0) {
                    val m = marks[dragMark]
                    if (outside) marks.removeAt(dragMark)
                    marks.sort(); onMarksChanged?.invoke()
                    if (!outside) {
                        // tap ou glissé sur une marque : on écoute la tranche qui commence là
                        val bs = bounds(); val k = bs.indexOf(m)
                        if (k >= 0 && k < bs.size - 1) audition(bs[k], bs[k + 1])
                    }
                } else if (!moved && downY >= topH) {
                    val s = sOf(e.x).toLong()
                    if (s > a + 64 && s < b - 64) {
                        marks.add(s); marks.sort(); onMarksChanged?.invoke()
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        // écoute directe de la tranche qui commence à la nouvelle marque
                        val bs = bounds(); val k = bs.indexOf(s)
                        if (k >= 0 && k < bs.size - 1) audition(bs[k], bs[k + 1])
                    }
                }
                dragMark = -1; outside = false; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { dragMark = -1; outside = false; invalidate() }
        }
        return true
    }

    private fun apply(x: Float) {
        val pd = pad(); val n = bufLen().toLong(); val minLen = 256L
        val s = sOf(x.coerceIn(0f, width.toFloat())).toLong().coerceIn(0, n)
        val end = pd.offset + pd.length
        when (drag) {
            1 -> { val off = s.coerceAtMost(end - minLen).coerceAtLeast(0); onChange?.invoke(off, end - off) }
            2 -> { val e2 = s.coerceAtLeast(pd.offset + minLen).coerceAtMost(n); onChange?.invoke(pd.offset, e2 - pd.offset) }
            3 -> { val off = (grabOff + (sOf(x) - grabS).toLong()).coerceIn(0, n - pd.length); onChange?.invoke(off, pd.length) }
        }
        invalidate()
    }
}
