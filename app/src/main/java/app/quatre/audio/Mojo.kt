package app.quatre.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * « Mojo » : la machine à bande sur la sortie générale.
 *  - compression + saturation façon Portastudio (tassement qui monte avec le niveau) ;
 *  - usure : le matériau sonore se dégrade — il perd sa définition, s'émiette en micro-grains,
 *    s'efface par endroits (dans l'esprit des Disintegration Loops), plutôt qu'un souffle cliché ;
 *  - wow & flutter réalistes (dérive lente aléatoire + scintillement), et secousses du téléphone.
 * Chaque élément a son propre dosage (0 = absent).
 */
class Mojo(private val sr: Int) {
    @Volatile var enabled = false
    @Volatile var sat = 0.5f
    @Volatile var comp = 0.5f
    @Volatile var wear = 0.3f
    @Volatile var wow = 0.4f
    /** Print-through : échos fantômes de la spire voisine (lus sur la bande par le moteur). */
    @Volatile var print = 0f
    /** Niveau de secousse 0..1, écrit par l'activité depuis l'accéléromètre. */
    @Volatile var shake = 0f

    var outL = 0f; var outR = 0f
    private val rnd = java.util.Random(7)

    // --- coefficients recalculés par bloc
    private var kSat = 0f; private var kComp = 0f; private var kWear = 0f; private var kWow = 0f
    private var drive = 1f; private var satNorm = 1f
    private var ratio = 1f
    private var makeup = 1f
    private var lpBase = 0.9f

    fun update() {
        val f = if (enabled) 1f else 0f
        kSat = f * sat; kComp = f * comp; kWear = f * wear; kWow = f * wow
        drive = 1f + kSat * 5f
        satNorm = 1f / softClip(drive * 0.5f) * 0.5f
        ratio = 1f + kComp * 4f
        // gain de compensation : niveau conservé pour un signal de référence (~ -9 dBFS)
        makeup = (1.0 / exp(-ln(0.35 / 0.12) * (1 - 1 / ratio))).toFloat()
        lpBaseHz = 18000.0 * (0.18).pow(kWear.toDouble())       // 18 kHz → ~3 kHz : les détails s'estompent
        lpBase = (1 - exp(-2 * PI * lpBaseHz / sr)).toFloat()
    }

    val active: Boolean get() = enabled || shake > 0.001f

    // --- compression
    private var env = 0f
    private val att = (1 - exp(-1.0 / (0.008 * sr))).toFloat()
    private val rel = (1 - exp(-1.0 / (0.18 * sr))).toFloat()

    // --- usure (inspirée des sections Degrade / Chew de ChowTape, réécrite) :
    //     micro-blocs de ~1,3 ms dont gain, filtre et « mâchage » varient au hasard → texture granuleuse ;
    //     poussière = bruit qui suit l'enveloppe du son ; perte de définition par passe-bas.
    private var l1 = 0f; private var r1 = 0f
    private var wEnv = 0f
    private val wAtt = (1 - exp(-1.0 / (0.002 * sr))).toFloat()
    private val wRel = (1 - exp(-1.0 / (0.06 * sr))).toFloat()
    private val micro = max(16, (0.0013 * sr).toInt())
    private var microN = 0
    private var gT = 1f; private var gS = 1f              // gain cible / lissé
    private var cT = 0.5f; private var cS = 0.5f          // coefficient de filtre cible / lissé
    private var pT = 1f; private var pS = 1f              // exposant de « mâchage »
    private var lpBaseHz = 18000.0
    private var agIn = 0f; private var agOut = 0f; private var agG = 1f
    private val agC = (1 - exp(-1.0 / (0.4 * sr))).toFloat()

    // scrape flutter (étage 4) : bruit rapide (filtré ~1,2 kHz) qui fait trembler la vitesse
    private var scr = 0.0; private var scr2 = 0.0
    private val scrC = 1 - exp(-2 * PI * 1200.0 / sr)

    // --- wow & flutter : ligne à retard modulée
    private val dSize = 8192; private val dMask = dSize - 1
    private val dL = FloatArray(dSize); private val dR = FloatArray(dSize)
    private var dw = 0
    private var wowPhase = 0.0; private var flPhase = 0.0
    private var wowWalk = 0.0; private var wowTarget = 0.0; private var wowTimer = 0
    private var flNoise = 0.0
    private var jolt = 0.0; private var joltTarget = 0.0
    private var curDelay = 0.012 * sr

    private var silentRun = 0

    fun process(inL: Float, inR: Float) {
        // silence prolongé : plus rien à traiter (les queues sont éteintes)
        if (inL == 0f && inR == 0f && shake <= 0.001f) {
            if (silentRun > sr / 2) { outL = 0f; outR = 0f; return }
            silentRun++
        } else silentRun = 0
        var l = inL; var r = inR

        // 1. compression (liée stéréo)
        if (kComp > 0f) {
            val lvl = max(abs(l), abs(r))
            env += (lvl - env) * (if (lvl > env) att else rel)
            val thr = 0.12f                                   // ≈ -18 dBFS
            val g = if (env > thr) exp(-ln(env / thr) * (1 - 1 / ratio)) * makeup else makeup
            // sous le seuil le makeup est plafonné pour ne pas faire remonter le bruit à l'excès
            val gg = if (env > thr) g else min(makeup, 1f + kComp)
            l *= gg; r *= gg
        }

        // 2. saturation (légère asymétrie = harmoniques paires)
        if (kSat > 0f) {
            val wet = kSat.coerceAtMost(1f)
            val sl = (softClip(l * drive * 0.5f + 0.03f * kSat) - softClip(0.03f * kSat)) * satNorm * 2f
            val sR = (softClip(r * drive * 0.5f + 0.03f * kSat) - softClip(0.03f * kSat)) * satNorm * 2f
            l += (sl - l) * wet; r += (sR - r) * wet
        }

        // 3. usure : tenue (pas de trous), la matière devient granuleuse et poussiéreuse en suivant la dynamique
        if (kWear > 0f) {
            val w = kWear
            val inPow = l * l + r * r
            val lvl = max(abs(l), abs(r))
            wEnv += (lvl - wEnv) * (if (lvl > wEnv) wAtt else wRel)

            // nouveaux tirages à chaque micro-bloc
            if (--microN <= 0) {
                microN = micro
                // gain : jusqu'à ±6 dB de scintillement aléatoire
                gT = 10f.pow((rnd.nextFloat() - 0.5f) * 12f * w / 20f)
                // filtre : la coupure saute autour de la base (plus ou moins un tiers d'octave à fond)
                val fc = lpBaseHz * (1 + (rnd.nextFloat() - 0.5f) * 0.9f * w)
                cT = (1 - exp(-2 * PI * fc.coerceIn(200.0, sr * 0.45) / sr)).toFloat()
                // « mâchage » : exposant > 1 qui ronge les détails fins sous l'enveloppe
                pT = 1f + rnd.nextFloat() * 2.2f * w
            }
            gS += (gT - gS) * 0.02f; cS += (cT - cS) * 0.02f; pS += (pT - pS) * 0.02f

            // mâchage relatif à l'enveloppe : la forme d'onde s'émiette sans perdre son niveau
            val e = wEnv + 1e-4f
            fun chew(x: Float): Float {
                val u = (x / e).coerceIn(-1f, 1f)
                val au = abs(u)
                val shaped = if (au < 1e-6f) 0f else Math.pow(au.toDouble(), pS.toDouble()).toFloat()
                return (if (u < 0) -shaped else shaped) * e
            }
            val chewMix = 0.65f * w
            l += (chew(l) - l) * chewMix
            r += (chew(r) - r) * chewMix

            // poussière : bruit proportionnel au niveau, avec une expansion forte sur les passages faibles
            // (≈ -26 dBFS et en dessous, elle s'efface vite ; silence = rien)
            val dustLvl = wEnv * min(1f, wEnv / 0.05f) * w
            val dust = (rnd.nextFloat() - 0.5f) * dustLvl * 0.5f
            l += dust; r += dust * 0.85f + (rnd.nextFloat() - 0.5f) * dustLvl * 0.12f

            // perte de définition (filtre qui scintille) + gain granuleux
            l1 += (l - l1) * cS; r1 += (r - r1) * cS
            l = l1 * gS; r = r1 * gS

            // gain automatique lent : l'usure ne doit pas faire baisser le niveau
            // ne s'adapte que s'il y a vraiment du son (> ≈ -50 dBFS) ; sinon revient doucement à 1
            agIn += (inPow - agIn) * agC; agOut += (l * l + r * r - agOut) * agC
            if (agIn > 2e-5f && agOut > 1e-9f) {
                val want = Math.sqrt((agIn / agOut).toDouble()).toFloat().coerceIn(0.6f, 1.8f)
                agG += (want - agG) * 0.0005f
            } else agG += (1f - agG) * 0.0005f
            l *= agG; r *= agG
        }

        // (toujours actif quand le mojo tourne : latence constante, pas de saut en changeant les réglages)
        val sh = shake
        run {
            wowPhase += 2 * PI * 0.55 / sr
            flPhase += 2 * PI * (8.5 + 1.5 * sin(wowPhase * 0.37)) / sr
            if (wowPhase > 2 * PI * 1000) wowPhase -= 2 * PI * 1000
            if (flPhase > 2 * PI) flPhase -= 2 * PI
            if (--wowTimer <= 0) { wowTimer = (sr * (0.3 + rnd.nextFloat() * 0.9)).toInt(); wowTarget = rnd.nextGaussian() }
            wowWalk += (wowTarget - wowWalk) * (3.0 / sr)
            flNoise += (rnd.nextGaussian() - flNoise) * (60.0 / sr)
            // secousses : à-coups aléatoires d'autant plus forts que ça secoue
            if (sh > 0.001f && rnd.nextFloat() < sh * 12f / sr) joltTarget = rnd.nextGaussian() * sh
            joltTarget *= (1 - 4.0 / sr)
            jolt += (joltTarget - jolt) * (40.0 / sr)
            val wowMs = kWow * (1.2 * sin(wowPhase) + 1.3 * wowWalk) + sh * 2.5 * sin(wowPhase * 2.3)
            val flMs = kWow * (0.11 * sin(flPhase) + 0.06 * flNoise)
            val target = (0.012 * sr) + (wowMs + flMs + jolt * 6.0) * sr / 1000
            curDelay += (target.coerceIn(sr * 0.002, sr * 0.05) - curDelay) * 0.01
            // scrape flutter (usure) : tremblement très rapide de la vitesse → flou autour du son
            var fast = 0.0
            if (kWear > 0f) {
                scr += (rnd.nextGaussian() - scr) * scrC; scr2 += (scr - scr2) * scrC
                fast = scr2 * kWear * 0.6          // quelques dixièmes d'échantillon : ≈ 0,1 à 0,5 % de vitesse
            }
            dL[dw and dMask] = l; dR[dw and dMask] = r
            val pos = dw - curDelay - fast
            var i = pos.toInt(); if (pos < i) i--
            val fr = (pos - i).toFloat()
            l = dL[i and dMask] + (dL[(i + 1) and dMask] - dL[i and dMask]) * fr
            r = dR[i and dMask] + (dR[(i + 1) and dMask] - dR[i and dMask]) * fr
            dw++
        }

        // limiteur doux final : jamais d'écrêtage dur
        outL = softClip(l); outR = softClip(r)
    }

    fun copySettingsFrom(o: Mojo) { enabled = o.enabled; sat = o.sat; comp = o.comp; wear = o.wear; wow = o.wow; print = o.print }
}
