package app.quatre.audio

import kotlin.math.abs
import kotlin.math.max

/** Découpe façon MPC : détection des attaques et parts égales, à l'intérieur d'une région [start, end). */
object Slicer {
    /** Sensibilité 0 = peu de tranches (grosses attaques), 2 = beaucoup. Renvoie les marques, sans le début de la région. */
    fun onsets(buf: FloatArray, start: Long, end: Long, sr: Int, sens: Int): List<Long> {
        val hop = 256
        val s0 = start.coerceIn(0, buf.size.toLong()).toInt()
        val s1 = end.coerceIn(0, buf.size.toLong()).toInt()
        val n = (s1 - s0) / hop
        if (n < 4) return emptyList()
        val e = FloatArray(n)
        var maxE = 0f
        for (k in 0 until n) {
            var acc = 0f
            val a = s0 + k * hop
            for (q in a until a + hop) acc += buf[q] * buf[q]
            e[k] = acc / hop; maxE = max(maxE, e[k])
        }
        if (maxE <= 1e-9f) return emptyList()
        val ratio = floatArrayOf(5f, 2.8f, 1.8f)[sens.coerceIn(0, 2)]
        val gate = floatArrayOf(0.03f, 0.012f, 0.004f)[sens.coerceIn(0, 2)] * maxE
        val minGap = (sr * floatArrayOf(0.12f, 0.08f, 0.05f)[sens.coerceIn(0, 2)] / hop).toInt().coerceAtLeast(1)
        val out = ArrayList<Long>()
        var last = 0                     // le début de la région compte comme une attaque
        for (k in 2 until n) {
            var prev = 0f; var cnt = 0
            for (q in max(0, k - 6) until k) { prev += e[q]; cnt++ }
            prev /= cnt
            if (e[k] > gate && e[k] > prev * ratio + 1e-9f && k - last >= minGap) {
                out.add(refine(buf, (s0 + k * hop).toLong(), s0.toLong()))
                last = k
                if (out.size >= 63) break
            }
        }
        return out
    }

    /** Recule un peu la marque (l'attaque commence avant la trame qui l'a détectée) et la pose sur un passage par zéro. */
    private fun refine(buf: FloatArray, pos: Long, floor: Long): Long {
        val p = (pos - 192).coerceAtLeast(floor).toInt()
        var best = p; var bv = Float.MAX_VALUE
        for (q in max(floor.toInt(), p - 128)..p) {
            if (q < 0 || q >= buf.size) continue
            val v = abs(buf[q]); if (v < bv) { bv = v; best = q }
        }
        return best.toLong()
    }

    fun equal(start: Long, end: Long, parts: Int): List<Long> {
        val len = end - start
        return (1 until parts).map { start + len * it / parts }
    }
}
