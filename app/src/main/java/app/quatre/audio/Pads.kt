package app.quatre.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Un pad du mode PERFORM : vide, sample ou effet. */
data class Pad(
    val type: Int = EMPTY,
    val name: String = "",
    // sample
    val bufferId: Int = 0,
    val offset: Long = 0,
    val length: Long = 0,
    val mode: Int = GATE,
    val repeat: Int = 0,          // 0 = non, sinon division : 4, 8, 16, 32
    val reversed: Boolean = false,
    val pitch: Int = 0,           // demi-tons
    val recordArmed: Boolean = false,
    // effet
    val fx: Int = PerfFx.STUTTER,
    val res: Float = 0.6f,        // résonance par défaut (filtre)
) {
    companion object {
        const val EMPTY = 0; const val SAMPLE = 1; const val EFFECT = 2
        const val ONE_SHOT = 0; const val GATE = 1; const val LOOP = 2
        const val COUNT = 12
    }
}

/**
 * Lecture des 12 pads (une voix par pad) + effets de performance sur le mix.
 * L'UI écrit l'état des doigts (appuyé, position x/y) ; le thread audio lit et joue.
 */
class PadEngine(private val engine: Engine) {
    private val sr = engine.sampleRate
    @Volatile var pads: Array<Pad> = Array(Pad.COUNT) { Pad() }

    // ---- état des doigts, écrit par l'UI
    val held = BooleanArray(Pad.COUNT)
    val px = FloatArray(Pad.COUNT) { 0.5f }
    val py = FloatArray(Pad.COUNT) { 0.5f }
    private val pressCount = IntArray(Pad.COUNT)
    fun down(i: Int, x: Float, y: Float) { px[i] = x; py[i] = y; held[i] = true; pressCount[i]++ }
    fun move(i: Int, x: Float, y: Float) { px[i] = x; py[i] = y }
    fun up(i: Int) { held[i] = false }

    // ---- voix (thread audio)
    private val seen = IntArray(Pad.COUNT)
    private val active = BooleanArray(Pad.COUNT)
    private val pos = DoubleArray(Pad.COUNT)
    private val env = FloatArray(Pad.COUNT)
    private val repeatLeft = DoubleArray(Pad.COUNT)
    /** Pads en boucle verrouillée : un tap lance, un second tap arrête. */
    val latched = BooleanArray(Pad.COUNT)
    fun playPos(i: Int): Double = pos[i]
    fun stopAll() { for (i in 0 until Pad.COUNT) { latched[i] = false; held[i] = false }; stopPreview() }
    val playing = BooleanArray(Pad.COUNT)        // pour l'affichage

    // ---- enregistrement sur un pad
    @Volatile var recordingPad = -1
        private set
    private var recBuf = FloatArray(0)
    private var recLen = 0
    var onPadRecorded: ((Int, FloatArray) -> Unit)? = null

    val perf = PerfFx(sr)
    var outL = 0f; var outR = 0f

    val busy: Boolean get() = active.any { it } || held.any { it } || latched.any { it } || perf.busy || recordingPad >= 0 || previewOn || pvReq != pvSeenReq

    // ---- écoute dans l'éditeur (voix à part : ne touche pas aux pads ni aux boucles)
    @Volatile private var pvBuf = 0
    @Volatile private var pvOff = 0L
    @Volatile private var pvLen = 0L
    @Volatile private var pvRev = false
    @Volatile private var pvRate = 1.0
    @Volatile private var pvReq = 0
    @Volatile private var pvStopReq = 0
    private var pvSeenReq = 0; private var pvSeenStop = 0
    private var pvPos = 0.0; private var pvEnv = 0f
    @Volatile var previewOn = false
        private set
    /** Position (en échantillons depuis le début de la région écoutée) et région, pour la tête de lecture de l'éditeur. */
    @Volatile var previewHead = -1L
        private set
    @Volatile var previewStart = 0L
        private set
    fun preview(bufferId: Int, offset: Long, length: Long, reversed: Boolean = false, pitch: Int = 0) {
        if (length <= 0) return
        pvBuf = bufferId; pvOff = offset; pvLen = length; pvRev = reversed; pvRate = 2.0.pow(pitch / 12.0)
        previewStart = offset
        pvReq++
    }
    fun stopPreview() { pvStopReq++ }

    /** Appelé une fois par échantillon audio. `inMono` = entrée (micro / radio) pour enregistrer sur un pad. */
    fun process(inMono: Float) {
        val pp = pads
        var l = 0f; var r = 0f
        val fpb = engine.framesPerBeat
        for (i in 0 until Pad.COUNT) {
            val p = pp[i]
            val pc = pressCount[i]
            val newPress = pc != seen[i]
            if (newPress) seen[i] = pc
            if (p.type == Pad.SAMPLE && p.recordArmed) {
                // pad armé : le tenir enregistre l'entrée
                if (newPress && recordingPad < 0) { recordingPad = i; recLen = 0; if (recBuf.size < sr * 4) recBuf = FloatArray(sr * 4) }
                if (recordingPad == i) {
                    if (held[i]) {
                        if (recLen == recBuf.size) recBuf = recBuf.copyOf(recBuf.size * 2)
                        recBuf[recLen++] = inMono
                    } else {
                        val data = recBuf.copyOf(recLen)
                        recordingPad = -1
                        onPadRecorded?.invoke(i, data)
                    }
                }
                continue
            }
            if (p.type != Pad.SAMPLE || p.length <= 0) { active[i] = false; playing[i] = false; latched[i] = false; continue }
            if (p.mode != Pad.LOOP) latched[i] = false
            val buf = engine.buffers[p.bufferId]
            if (buf == null) { active[i] = false; continue }
            val rate = 2.0.pow(p.pitch / 12.0)
            if (newPress) {
                if (p.mode == Pad.LOOP && latched[i]) latched[i] = false          // second tap : arrêt
                else {
                    latched[i] = p.mode == Pad.LOOP
                    active[i] = true; pos[i] = 0.0; env[i] = 0f; repeatLeft[i] = if (p.repeat > 0) fpb * 4.0 / p.repeat else 0.0
                }
            }
            if (!active[i]) { playing[i] = false; continue }
            // répétition tant que tenu
            if (p.repeat > 0 && held[i]) {
                repeatLeft[i] -= 1.0
                if (repeatLeft[i] <= 0) { pos[i] = 0.0; env[i] = 0f; repeatLeft[i] += fpb * 4.0 / p.repeat }
            }
            val gateOpen = when (p.mode) { Pad.ONE_SHOT -> true; Pad.LOOP -> latched[i]; else -> held[i] }
            val target = if (gateOpen || (p.repeat > 0 && held[i])) 1f else 0f
            env[i] += (target - env[i]) * (if (target > env[i]) 0.06f else 0.004f)   // attaque ~0,3 ms, relâche ~5 ms
            if (target == 0f && env[i] < 1e-4f) { active[i] = false; playing[i] = false; continue }
            var ph = pos[i]
            if (ph >= p.length) {
                if (p.mode == Pad.LOOP && latched[i]) ph %= p.length.toDouble()
                else { active[i] = false; playing[i] = false; continue }
            }
            val local = if (p.reversed) p.length - 1 - ph else ph
            val bp = p.offset + local
            val i0 = bp.toInt()
            val v = if (i0 >= 0 && i0 + 1 < buf.size) buf[i0] + (buf[i0 + 1] - buf[i0]) * (bp - i0).toFloat() else 0f
            // micro-fondu au début et à la fin de la région
            val edge = min(1.0, min(ph / 64.0, (p.length - ph) / 64.0)).toFloat()
            val s = v * env[i] * edge * 0.85f
            l += s; r += s
            pos[i] = ph + rate
            playing[i] = true
        }
        // voix d'écoute de l'éditeur
        if (pvStopReq != pvSeenStop) { pvSeenStop = pvStopReq; pvLenStop = true }
        if (pvReq != pvSeenReq) { pvSeenReq = pvReq; pvPos = 0.0; pvEnv = 0f; pvLenStop = false; previewOn = true; previewHead = 0 }
        if (previewOn) {
            val buf = engine.buffers[pvBuf]
            val len = pvLen
            if (buf == null || pvPos >= len) { previewOn = false; previewHead = -1; pvLenStop = false }
            else {
                val target = if (pvLenStop) 0f else 1f
                pvEnv += (target - pvEnv) * (if (target > pvEnv) 0.06f else 0.004f)
                if (target == 0f && pvEnv < 1e-4f) { previewOn = false; previewHead = -1; pvLenStop = false }
                else {
                    val ph = pvPos
                    val local = if (pvRev) len - 1 - ph else ph
                    val bp = pvOff + local
                    val i0 = bp.toInt()
                    val v = if (i0 >= 0 && i0 + 1 < buf.size) buf[i0] + (buf[i0 + 1] - buf[i0]) * (bp - i0).toFloat() else 0f
                    val edge = min(1.0, min(ph / 64.0, (len - ph) / 64.0)).toFloat()
                    val sv = v * pvEnv * edge * 0.85f
                    l += sv; r += sv
                    previewHead = local.toLong()
                    pvPos = ph + pvRate
                }
            }
        }
        outL = l; outR = r
    }
    private var pvLenStop = false

    /** Effets de performance : appliqués au mix tant qu'un pad effet est tenu. */
    fun processFx(l: Float, r: Float) {
        val pp = pads
        var any = false
        for (i in 0 until Pad.COUNT) if (held[i] && pp[i].type == Pad.EFFECT) { any = true; break }
        if (!any && !perf.busy) { perf.capture(l, r); return }
        perf.beginFrame()
        for (i in 0 until Pad.COUNT) {
            val p = pp[i]
            if (p.type == Pad.EFFECT && held[i]) perf.engage(p.fx, px[i], py[i], p.res)
        }
        perf.process(l, r, engine.framesPerBeat)
    }
}

/**
 * Les dix effets de performance. Tous lisent une mémoire tampon du mix (4 s) :
 * stutter, cutter, pitch, clock, reverse, freeze, écho, lo-fi, filtre (bande résonante), tangage.
 */
class PerfFx(private val sr: Int) {
    companion object {
        const val STUTTER = 0; const val CUTTER = 1; const val PITCH = 2; const val CLOCK = 3; const val REVERSE = 4
        const val FREEZE = 5; const val ECHO = 6; const val LOFI = 7; const val FILTER = 8; const val WOBBLE = 9
        val NAMES = arrayOf("STUTTER", "CUTTER", "PITCH", "CLOCK", "REVERSE", "FREEZE", "ÉCHO", "LO-FI", "FILTRE", "TANGAGE")
        val HINTS = arrayOf("glisse : 1/4 → 1/32", "gate rythmique", "paliers ±5 / ±7 / ±12", "×½ ← → ×2", "à l'envers",
            "fige le son", "écho lancé", "résolution ↓", "bande résonante", "la bande tangue")
        const val N = 10
        private val DIVS = intArrayOf(4, 8, 16, 32)
        private val STEPS = intArrayOf(-12, -7, -5, 0, 5, 7, 12)
    }

    private val size = Integer.highestOneBit(sr * 4) shl 1
    private val mask = size - 1
    private val bL = FloatArray(size); private val bR = FloatArray(size)
    private var w = 0L

    private val on = BooleanArray(N); private val x = FloatArray(N); private val y = FloatArray(N)
    private val mix = FloatArray(N)                  // fondu d'entrée / sortie de chaque effet
    private val anchor = LongArray(N)                // position de capture au déclenchement
    private val t = DoubleArray(N)                   // tête de lecture interne
    private var resDefault = 0.6f
    var outL = 0f; var outR = 0f
    val busy: Boolean get() = mix.any { it > 1e-4f } || echoTail > 0

    fun beginFrame() { for (k in 0 until N) on[k] = false }

    /** Chemin léger quand aucun effet ne tourne : on ne fait qu'alimenter la mémoire tampon. */
    fun capture(l: Float, r: Float) {
        val wi = (w and mask.toLong()).toInt()
        bL[wi] = l; bR[wi] = r; w++
        outL = l; outR = r
    }
    fun engage(fx: Int, xx: Float, yy: Float, res: Float) {
        if (!on[fx] && mix[fx] < 1e-4f) { anchor[fx] = w; t[fx] = 0.0 }   // nouvelle prise du tampon
        on[fx] = true; x[fx] = xx; y[fx] = yy; if (fx == FILTER) resDefault = res
    }

    private fun rd(buf: FloatArray, p: Double): Float {
        var i = p.toLong(); if (p < i) i--
        val f = (p - i).toFloat()
        val a = buf[(i and mask.toLong()).toInt()]; val b = buf[((i + 1) and mask.toLong()).toInt()]
        return a + (b - a) * f
    }

    // états des effets
    private var cutPh = 0.0
    private var pitchPh = 0.0
    private var lofiHold = 0; private var lofiL = 0f; private var lofiR = 0f
    private var svL1 = 0f; private var svL2 = 0f; private var svR1 = 0f; private var svR2 = 0f
    private val echoSize = Integer.highestOneBit(sr * 2) shl 1
    private val eL = FloatArray(echoSize); private val eR = FloatArray(echoSize)
    private var ew = 0; private var echoTail = 0; private var echoTime = 0.0; private var echoFb = 0.5f
    private var wobPh = 0.0
    private val rnd = java.util.Random(3)
    private val gPos = DoubleArray(4); private val gT = IntArray(4); private val gLen = IntArray(4)

    fun process(inL: Float, inR: Float, fpb: Double) {
        val wi = (w and mask.toLong()).toInt()
        bL[wi] = inL; bR[wi] = inR
        var l = inL; var r = inR
        for (k in 0 until N) mix[k] += ((if (on[k]) 1f else 0f) - mix[k]) * 0.004f   // ~5 ms

        // STUTTER : boucle la dernière division
        if (mix[STUTTER] > 1e-4f) {
            val div = DIVS[(x[STUTTER] * 3.999f).toInt().coerceIn(0, 3)]
            val seg = max(64.0, fpb * 4.0 / div)
            val p = (t[STUTTER] % seg)
            val a = anchor[STUTTER] - seg
            val fade = min(1.0, min(p / 48.0, (seg - p) / 48.0)).toFloat()
            val sl = rd(bL, a + p) * fade; val srr = rd(bR, a + p) * fade
            val m = mix[STUTTER]
            l += (sl - l) * m; r += (srr - r) * m
            t[STUTTER] += 1.0
        }
        // CUTTER : gate rythmique (division = x, durée d'ouverture = y)
        if (mix[CUTTER] > 1e-4f) {
            val div = DIVS[(x[CUTTER] * 3.999f).toInt().coerceIn(0, 3)]
            val period = fpb * 4.0 / div
            cutPh = (cutPh + 1.0 / period) % 1.0
            val duty = 0.2 + 0.6 * (1 - y[CUTTER])
            val gate = if (cutPh < duty) 1f else 0f
            val sm = (min(1.0, min(cutPh / 0.02, abs(cutPh - duty) / 0.02))).toFloat()
            val g = 1f - mix[CUTTER] * (1f - gate * sm)
            l *= g; r *= g
        }
        // PITCH : transposition par paliers (décaleur à deux têtes)
        if (mix[PITCH] > 1e-4f) {
            val st = STEPS[(x[PITCH] * 6.999f).toInt().coerceIn(0, 6)]
            val ratio = 2.0.pow(st / 12.0)
            val win = 0.06 * sr
            pitchPh = (pitchPh + (1 - ratio)) % win; if (pitchPh < 0) pitchPh += win
            val d1 = pitchPh; val d2 = (pitchPh + win / 2) % win
            val g1 = sin(PI * d1 / win).toFloat(); val g2 = sin(PI * d2 / win).toFloat()
            val pl = rd(bL, w - d1 - 1) * g1 + rd(bL, w - d2 - 1) * g2
            val pr = rd(bR, w - d1 - 1) * g1 + rd(bR, w - d2 - 1) * g2
            val m = mix[PITCH]; l += (pl - l) * m; r += (pr - r) * m
        }
        // CLOCK : rejoue le dernier temps à ×½ ou ×2
        if (mix[CLOCK] > 1e-4f) {
            val rate = if (x[CLOCK] < 0.5f) 0.5 else 2.0
            val seg = fpb
            val a = anchor[CLOCK] - seg
            val p = t[CLOCK] % seg
            val fade = min(1.0, min(p / 64.0, (seg - p) / 64.0)).toFloat()
            val cl = rd(bL, a + p) * fade; val cr = rd(bR, a + p) * fade
            val m = mix[CLOCK]; l += (cl - l) * m; r += (cr - r) * m
            t[CLOCK] += rate
        }
        // REVERSE : le dernier temps à l'envers, en boucle
        if (mix[REVERSE] > 1e-4f) {
            val seg = fpb
            val p = t[REVERSE] % seg
            val fade = min(1.0, min(p / 64.0, (seg - p) / 64.0)).toFloat()
            val q = anchor[REVERSE] - p
            val rl = rd(bL, q) * fade; val rr = rd(bR, q) * fade
            val m = mix[REVERSE]; l += (rl - l) * m; r += (rr - r) * m
            t[REVERSE] += 1.0
        }
        // FREEZE : nuage de grains figé sur les 250 dernières ms
        if (mix[FREEZE] > 1e-4f) {
            val win = 0.25 * sr
            var fl = 0f; var fr = 0f
            for (g in 0 until 4) {
                if (gT[g] <= 0) { gLen[g] = (sr * (0.06 + rnd.nextFloat() * 0.06)).toInt(); gT[g] = gLen[g]; gPos[g] = anchor[FREEZE] - win + rnd.nextFloat() * (win - gLen[g]) }
                val tt = gLen[g] - gT[g]
                val e = sin(PI * tt / gLen[g]).toFloat()
                fl += rd(bL, gPos[g] + tt) * e; fr += rd(bR, gPos[g] + tt) * e
                gT[g]--
            }
            val m = mix[FREEZE] * (0.5f + 0.5f * y[FREEZE])
            l += (fl * 0.55f - l) * m; r += (fr * 0.55f - r) * m
        }
        // ÉCHO : tant que tenu, le son part dans l'écho ; en lâchant, l'écho continue et s'éteint
        run {
            val engaged = mix[ECHO] > 1e-4f
            if (engaged) {
                val div = intArrayOf(8, 6, 4, 2)[(x[ECHO] * 3.999f).toInt().coerceIn(0, 3)]
                echoTime = fpb * 4.0 / div
                echoFb = 0.35f + 0.55f * (1 - y[ECHO])
                echoTail = sr * 8
            }
            if (echoTail > 0) {
                val p = ew - echoTime.coerceIn(64.0, echoSize - 2.0)
                var i0 = p.toInt(); if (p < i0) i0--
                val f = (p - i0).toFloat()
                val m = echoSize - 1
                val el = eL[i0 and m] + (eL[(i0 + 1) and m] - eL[i0 and m]) * f
                val er = eR[i0 and m] + (eR[(i0 + 1) and m] - eR[i0 and m]) * f
                val send = mix[ECHO]
                eL[ew and m] = softClip(inL * send + er * echoFb)     // ping-pong
                eR[ew and m] = softClip(inR * send + el * echoFb)
                ew++
                l += el; r += er
                echoTail--
                if (!engaged && abs(el) + abs(er) < 1e-5f && echoTail > sr / 2) echoTail = sr / 2
            }
        }
        // LO-FI : moins d'échantillons et moins de bits
        if (mix[LOFI] > 1e-4f) {
            val hold = 1 + (x[LOFI] * 15).toInt()
            val bits = 4 + ((1 - y[LOFI]) * 8).toInt()
            if (--lofiHold <= 0) { lofiHold = hold; lofiL = l; lofiR = r }
            val q = (1 shl bits).toFloat()
            val ql = Math.round(lofiL * q) / q; val qr = Math.round(lofiR * q) / q
            val m = mix[LOFI]; l += (ql - l) * m; r += (qr - r) * m
        }
        // FILTRE : bande résonante façon DJ (x = fréquence, y = résonance)
        if (mix[FILTER] > 1e-4f) {
            val fc = 120.0 * (6000.0 / 120.0).pow(x[FILTER].toDouble())
            val q = 0.7 + (1 - y[FILTER]) * 0.5 * 18 + resDefault * 6
            val f = (2 * sin(PI * fc / sr)).toFloat().coerceAtMost(1.2f)
            val damp = (1.0 / q).toFloat()
            // filtre à variable d'état (Chamberlin)
            svL2 += f * svL1; val hpL = l - svL2 - damp * svL1; svL1 += f * hpL
            svR2 += f * svR1; val hpR = r - svR2 - damp * svR1; svR1 += f * hpR
            val gain = (0.8f + damp).coerceAtMost(1.6f)
            val m = mix[FILTER]
            l += (softClip(svL1 * gain) - l) * m; r += (softClip(svR1 * gain) - r) * m
        } else { svL1 *= 0.99f; svL2 *= 0.99f; svR1 *= 0.99f; svR2 *= 0.99f }
        // TANGAGE : la bande tangue (x = vitesse, y = profondeur)
        if (mix[WOBBLE] > 1e-4f) {
            wobPh += 2 * PI * (0.5 + x[WOBBLE] * 7.5) / sr
            val depth = (0.5 + (1 - y[WOBBLE]) * 7.0) * sr / 1000
            val d = depth * (1 + sin(wobPh)) + 32
            val wl = rd(bL, w - d); val wr = rd(bR, w - d)
            val m = mix[WOBBLE]; l += (wl - l) * m; r += (wr - r) * m
        }
        w++
        outL = l; outR = r
    }
}
