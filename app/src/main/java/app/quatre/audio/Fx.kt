package app.quatre.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Saturation douce (approximation rationnelle de tanh), bornée à ±1. */
@Suppress("NOTHING_TO_INLINE")
inline fun softClip(x: Float): Float {
    val c = x.coerceIn(-3f, 3f)
    val c2 = c * c
    return c * (27f + c2) / (27f + 9f * c2)
}

private fun pow2(n: Int): Int { var p = 1; while (p < n) p = p shl 1; return p }

/**
 * Un effet de la chaîne FX (A puis B, en série) : un effet au choix, deux réglages et un DRY/WET.
 * WET à 0 = effet coupé (aucun calcul). Les trois effets existent en permanence (aucune allocation
 * au changement) ; seul le choisi tourne. Si plus rien n'entre et que la queue est éteinte, il se met en veille.
 */
class FxSlot(val sampleRate: Int, initialType: Int) {
    @Volatile var type = initialType
    @Volatile var p1 = 0.5f       // RVB : decay (taille incluse) | DLY : temps   | DIST : drive
    @Volatile var p2 = 0.4f       // RVB : sombre                 | DLY : répét.  | DIST : ton
    @Volatile var mix = 0f        // dry/wet ; 0 = coupé

    val reverb = Reverb(sampleRate)
    val delay = TapeDelay(sampleRate)
    val distL = Drive(sampleRate)
    val distR = Drive(sampleRate)

    var outL = 0f; var outR = 0f
    /** Partie « effet » seule (déjà multipliée par le dosage wet) et gain du sec, pour un usage en départ. */
    var wetL = 0f; var wetR = 0f
    var dryG = 1f; private set
    var wetG = 0f; private set
    private var idle = 0
    private var lastType = initialType

    /** Traite un échantillon stéréo ; résultat (dry + wet) dans outL / outR. */
    fun process(inL: Float, inR: Float) {
        val t = type
        if (t != lastType) { lastType = t; idle = 0; reverb.clear(); delay.clear(); distL.clear(); distR.clear() }
        if (wetG == 0f) { outL = inL; outR = inR; wetL = 0f; wetR = 0f; return }
        val silent = inL == 0f && inR == 0f
        if (silent && idle > sampleRate / 2) { outL = 0f; outR = 0f; wetL = 0f; wetR = 0f; return }
        var wl: Float; var wr: Float
        when (t) {
            REVERB -> { reverb.process((inL + inR) * 0.5f); wl = reverb.outL; wr = reverb.outR }
            DELAY -> { delay.process((inL + inR) * 0.5f); wl = delay.outL; wr = delay.outR }
            else -> { distL.process(inL); distR.process(inR); wl = distL.out; wr = distR.out }
        }
        val selfOsc = (t == REVERB && p1 > 0.9f) || (t == DELAY && p2 > 0.9f)
        idle = if (silent && !selfOsc && abs(wl) + abs(wr) < 1e-5f) idle + 1 else 0
        wetL = wl * wetG; wetR = wr * wetG
        outL = inL * dryG + wetL
        outR = inR * dryG + wetR
    }

    /** Une fois par bloc audio : coefficients et courbe dry/wet. */
    fun update() {
        when (type) {
            REVERB -> reverb.set(p1, p2)
            DELAY -> delay.set(p1, p2)
            else -> { distL.set(p1, p2); distR.set(p1, p2) }
        }
        val m = mix
        if (type == DIST) { dryG = 1f - m; wetG = m }
        else {
            // reverb / delay : le sec reste plein jusqu'à 50 %, le mouillé monte jusqu'à 50 %
            dryG = min(1f, 2f * (1f - m)); wetG = min(1f, 2f * m)
        }
        if (m <= 0f) wetG = 0f
    }

    companion object {
        const val REVERB = 0; const val DELAY = 1; const val DIST = 2
        val NAMES = arrayOf("RVB", "DLY", "DIST")
        /** Temps du delay (ms) pour une position 0..1 de la commande : échelle log 20 ms → 1,5 s. */
        fun delayMs(v: Float): Double = 20.0 * (1500.0 / 20.0).pow(v.toDouble())
        fun delayPos(ms: Double): Float = (Math.log(ms / 20.0) / Math.log(1500.0 / 20.0)).toFloat()
    }
}

/**
 * Reverb FDN 8 lignes (matrice de Hadamard), diffusion d'entrée par 4 passe-tout, deux lignes modulées.
 * DECAY règle à la fois la taille et la durée : de la petite chambre dense au grand espace,
 * jusqu'à l'auto-oscillation au-delà de 90 % (tenue par une saturation douce dans la boucle).
 * SOMBRE : amortissement des aigus dans la queue.
 */
class Reverb(private val sr: Int) {
    private val baseMs = doubleArrayOf(29.7, 37.1, 41.1, 43.7, 53.0, 59.9, 67.3, 79.1)
    private val size = pow2((0.2 * sr * 2.3).toInt() + 64)
    private val mask = size - 1
    private val lines = Array(8) { FloatArray(size) }
    private var w = 0
    private val len = DoubleArray(8)        // longueurs lissées (frames)
    private val lenT = DoubleArray(8)       // cibles
    private val g = FloatArray(8)
    private val lp = FloatArray(8)
    private var damp = 0.5f
    private val y = FloatArray(8)

    // diffusion d'entrée
    private val apMs = doubleArrayOf(4.77, 3.59, 12.73, 9.30)
    private val apBuf = Array(4) { FloatArray(pow2((0.03 * sr).toInt())) }
    private val apLen = IntArray(4) { (apMs[it] * sr / 1000).toInt() }
    private val apIdx = IntArray(4)

    private var lfo1 = 0.0; private var lfo2 = 0.0
    private val lfoInc1 = 2 * PI * 0.31 / sr; private val lfoInc2 = 2 * PI * 0.47 / sr
    private val modDepth = 0.0007 * sr
    var outL = 0f; var outR = 0f

    init { set(0.5f, 0.4f); for (i in 0 until 8) len[i] = lenT[i] }

    fun clear() { lines.forEach { it.fill(0f) }; apBuf.forEach { it.fill(0f) }; lp.fill(0f) }

    fun set(decay: Float, dark: Float) {
        // la taille suit le decay : court = petite chambre, long = grand espace
        val sizeKnob = (decay / 0.9f).coerceAtMost(1f)
        val scale = 0.22 + sizeKnob.toDouble().pow(1.3) * 2.0
        for (i in 0 until 8) lenT[i] = baseMs[i] * scale * sr / 1000
        if (decay <= 0.9f) {
            val rt = 0.25 * (15.0 / 0.25).pow(decay / 0.9)       // 0,25 s → 15 s
            for (i in 0 until 8) g[i] = 10.0.pow(-3.0 * lenT[i] / (rt * sr)).toFloat()
        } else {
            val over = (1.0 + (decay - 0.9) / 0.1 * 0.012).toFloat()  // > 1 : auto-oscillation
            for (i in 0 until 8) g[i] = over
        }
        // sombre : 12 kHz (clair) → 1,2 kHz (très sombre)
        val fc = 12000.0 * (0.1).pow(dark.toDouble())
        damp = (1 - exp(-2 * PI * fc / sr)).toFloat()
    }

    private fun read(buf: FloatArray, delay: Double): Float {
        val pos = w - delay
        val i = floor(pos)
        val fr = (pos - i).toFloat()
        val a = buf[i and mask]; val b = buf[(i + 1) and mask]
        return a + (b - a) * fr
    }
    private fun floor(d: Double): Int { val i = d.toInt(); return if (d < i) i - 1 else i }

    fun process(x: Float) {
        // diffusion
        var d = x
        for (k in 0 until 4) {
            val buf = apBuf[k]; val m = buf.size - 1
            val idx = apIdx[k]
            val delayed = buf[(idx - apLen[k]) and m]
            val v = d + delayed * 0.62f
            buf[idx and m] = v
            d = delayed - v * 0.62f
            apIdx[k] = idx + 1
        }
        lfo1 += lfoInc1; lfo2 += lfoInc2
        if (lfo1 > 2 * PI) lfo1 -= 2 * PI
        if (lfo2 > 2 * PI) lfo2 -= 2 * PI
        val m1 = sin(lfo1) * modDepth; val m2 = sin(lfo2) * modDepth
        for (i in 0 until 8) {
            len[i] += (lenT[i] - len[i]) * 0.0005
            val l = len[i] + when (i) { 3 -> m1; 6 -> m2; else -> 0.0 }
            val v = read(lines[i], l)
            lp[i] += (v - lp[i]) * damp
            y[i] = lp[i]
        }
        // Hadamard 8 (papillons), normalisé
        var a0 = y[0] + y[1]; var a1 = y[0] - y[1]; var a2 = y[2] + y[3]; var a3 = y[2] - y[3]
        var a4 = y[4] + y[5]; var a5 = y[4] - y[5]; var a6 = y[6] + y[7]; var a7 = y[6] - y[7]
        val b0 = a0 + a2; val b2 = a0 - a2; val b1 = a1 + a3; val b3 = a1 - a3
        val b4 = a4 + a6; val b6 = a4 - a6; val b5 = a5 + a7; val b7 = a5 - a7
        val n = 0.35355339f
        val z0 = (b0 + b4) * n; val z4 = (b0 - b4) * n; val z1 = (b1 + b5) * n; val z5 = (b1 - b5) * n
        val z2 = (b2 + b6) * n; val z6 = (b2 - b6) * n; val z3 = (b3 + b7) * n; val z7 = (b3 - b7) * n
        val inj = d * 0.5f
        val wi = w and mask
        lines[0][wi] = softClip(inj + z0 * g[0]); lines[1][wi] = softClip(inj + z1 * g[1])
        lines[2][wi] = softClip(inj + z2 * g[2]); lines[3][wi] = softClip(inj + z3 * g[3])
        lines[4][wi] = softClip(inj + z4 * g[4]); lines[5][wi] = softClip(inj + z5 * g[5])
        lines[6][wi] = softClip(inj + z6 * g[6]); lines[7][wi] = softClip(inj + z7 * g[7])
        w++
        outL = (y[0] + y[2] + y[4] + y[6]) * 0.4f
        outR = (y[1] + y[3] + y[5] + y[7]) * 0.4f
    }
}

/**
 * Écho à bande en temps libre : le temps glisse (la hauteur des répétitions suit), répétitions
 * assombries et saturées, jusqu'à l'auto-oscillation au-delà de 90 % de RÉPÉT.
 */
class TapeDelay(private val sr: Int) {
    private val size = pow2(sr * 2 + 64)
    private val mask = size - 1
    private val buf = FloatArray(size)
    private var w = 0
    private var timeT = 0.3 * sr; private var time = timeT
    private var fb = 0.4f
    private var lp = 0f; private var hp = 0f
    private val lpC = (1 - exp(-2 * PI * 3200.0 / sr)).toFloat()
    private val hpC = (1 - exp(-2 * PI * 140.0 / sr)).toFloat()
    private val smooth = 1.0 / (0.08 * sr)
    private val spread = 0.011 * sr
    var outL = 0f; var outR = 0f

    fun clear() { buf.fill(0f); lp = 0f; hp = 0f }

    fun set(timeKnob: Float, repeats: Float) {
        timeT = FxSlot.delayMs(timeKnob) * sr / 1000
        fb = if (repeats <= 0.9f) repeats / 0.9f * 0.92f else 0.92f + (repeats - 0.9f) / 0.1f * 0.2f
    }

    private fun read(delay: Double): Float {
        val pos = w - delay
        var i = pos.toInt(); if (pos < i) i--
        val fr = (pos - i).toFloat()
        val a = buf[i and mask]; val b = buf[(i + 1) and mask]
        return a + (b - a) * fr
    }

    fun process(x: Float) {
        time += (timeT - time) * smooth
        val v = read(time)
        lp += (v - lp) * lpC
        hp += (lp - hp) * hpC
        val fbSig = lp - hp
        buf[w and mask] = softClip(x + fbSig * fb)
        w++
        outL = v
        outR = read(time + spread)
    }
}

/** Distorsion parallèle : drive asymétrique + ton. */
class Drive(private val sr: Int) {
    private var pre = 4f; private var bias = 0.05f; private var biasOut = 0f
    private var lpC = 0.5f; private var lp = 0f
    var out = 0f

    fun clear() { lp = 0f }

    fun set(drive: Float, tone: Float) {
        pre = 1f + drive * drive * 40f
        bias = 0.12f * drive
        biasOut = softClip(bias)
        val fc = 1500.0 * (12000.0 / 1500.0).pow(tone.toDouble())
        lpC = (1 - exp(-2 * PI * fc / sr)).toFloat()
    }

    fun process(x: Float) {
        val y = softClip(x * pre + bias) - biasOut
        lp += (y - lp) * lpC
        out = lp * 0.55f
    }
}

/** Tilt EQ une bande : pivot ~700 Hz, ±6 dB aux extrêmes. `gh` = gain des aigus (gainFor), graves = 1/gh. */
class Tilt(sr: Int) {
    private val c = (1 - exp(-2 * PI * 700.0 / sr)).toFloat()
    private var low = 0f
    fun process(x: Float, gh: Float): Float {
        low += (x - low) * c
        if (gh == 1f) return x
        return low / gh + (x - low) * gh
    }
    companion object { fun gainFor(tilt: Float): Float = if (tilt == 0f) 1f else 10f.pow(tilt * 6f / 20f) }
}
