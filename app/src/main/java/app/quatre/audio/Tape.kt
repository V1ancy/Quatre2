package app.quatre.audio

/**
 * Un bloc audio posé sur la bande (façon OP-1) : il pointe vers une zone d'un buffer.
 * Toutes les positions sont en frames (échantillons mono) au taux de l'engine.
 */
data class Clip(
    val id: Long,
    val track: Int,
    val bufferId: Int,
    val start: Long,          // position sur la bande (frames)
    val offset: Double,       // début de la zone dans le buffer (frames source)
    val length: Long,         // longueur sur la bande (frames)
    val gain: Float = 1f,
    val reversed: Boolean = false,
    /** Frames source lues par frame de bande : >1 = accéléré / plus court, <1 = ralenti / plus long. */
    val stretch: Double = 1.0,
    /** MODE_TAPE : la hauteur suit la vitesse. MODE_GRAIN : durée et hauteur indépendantes. */
    val mode: Int = MODE_TAPE,
    val pitch: Double = 0.0,      // demi-tons (mode granulaire)
    val grainMs: Double = 80.0,   // taille des grains
    val flux: Double = 0.0,       // 0..1, aléatoire sur la position des grains
    val fadeIn: Long = 0,         // fondu d'entrée (frames de bande)
    val fadeOut: Long = 0,        // fondu de sortie
    val xfIn: Long = 0,           // crossfade avec le bloc collé avant (centré sur la jonction)
    val xfOut: Long = 0,          // crossfade avec le bloc collé après
) {
    val end: Long get() = start + length
    val srcLength: Double get() = length * stretch
    val pitchRatio: Double = Math.pow(2.0, pitch / 12.0)

    /** Position source (0..srcLength) → position dans le buffer. */
    fun srcToBuffer(src: Double): Double =
        if (reversed) offset + srcLength - 1 - src else offset + src

    /** Position locale sur la bande (0..length) → position dans le buffer (lecture « bande »). */
    fun bufferPos(local: Double): Double = srcToBuffer(local * stretch)

    /** Sous-bloc couvrant [a, b) sur la bande (a/b bornés au bloc). */
    fun sub(a: Long, b: Long, newId: Long): Clip {
        val s = maxOf(a, start)
        val e = minOf(b, end)
        val newOffset = if (reversed) offset + (end - e) * stretch else offset + (s - start) * stretch
        return copy(
            id = newId, start = s, offset = newOffset, length = e - s,
            fadeIn = if (s == start) minOf(fadeIn, e - s) else 0,
            fadeOut = if (e == end) minOf(fadeOut, e - s) else 0,
            xfIn = if (s == start) xfIn else 0,
            xfOut = if (e == end) xfOut else 0,
        )
    }

    /**
     * Rogne / rallonge le bloc sur [s, e) sans toucher au son qui reste en place :
     * l'audio caché sous les bords revient si on retire. Borné par le buffer source.
     */
    fun trimmed(s0: Long, e0: Long, bufSize: Int): Clip {
        var s = s0; var e = e0
        // limites disponibles dans le buffer
        val k = stretch
        if (!reversed) {
            val minS = start - (offset / k).toLong()                      // offset ≥ 0
            val maxE = start + ((bufSize - offset) / k).toLong()          // fin du buffer
            s = s.coerceAtLeast(minS); e = e.coerceAtMost(maxE)
        } else {
            val maxE = end + (offset / k).toLong()
            val minS = end - ((bufSize - offset) / k).toLong()
            s = s.coerceAtLeast(minS); e = e.coerceAtMost(maxE)
        }
        if (e - s < 64) return this
        val newOffset = if (!reversed) offset + (s - start) * k else offset + (end - e) * k
        return copy(start = s, offset = newOffset.coerceAtLeast(0.0), length = e - s,
            fadeIn = if (s == start) fadeIn else minOf(fadeIn, e - s), fadeOut = if (e == end) fadeOut else minOf(fadeOut, e - s),
            xfIn = if (s == start) xfIn else 0, xfOut = if (e == end) xfOut else 0)
    }

    /** Fait glisser l'audio dans le bloc (les bords restent), de `dFrames` de bande ; borné par le buffer. */
    fun slipped(dFrames: Double, bufSize: Int): Clip {
        val k = stretch
        val maxOff = (bufSize - srcLength).coerceAtLeast(0.0)
        val no = if (!reversed) offset - dFrames * k else offset + dFrames * k
        return copy(offset = no.coerceIn(0.0, maxOff))
    }

    /** Change la longueur sur la bande en gardant la même zone source (étirement). */
    fun withLength(newLength: Long): Clip {
        val l = newLength.coerceIn(64L, (srcLength * 8).toLong().coerceAtLeast(64L))
        val k = (srcLength / l).coerceIn(1.0 / 8, 8.0)
        val nl = (srcLength / k).toLong().coerceAtLeast(1L)
        val f = nl.toDouble() / length
        return copy(length = nl, stretch = k, fadeIn = (fadeIn * f).toLong(), fadeOut = (fadeOut * f).toLong())
    }

    companion object {
        const val MODE_TAPE = 0
        const val MODE_GRAIN = 1
    }
}

/** État immuable de la bande : l'audio thread le lit, l'UI le remplace en bloc. */
class Tape(val clips: List<Clip>) {
    /**
     * Blocs par piste, triés. Les crossfades ne sont gardés (pour la lecture) que là où deux blocs
     * se touchent vraiment : déplacer ou supprimer un bloc les annule d'office.
     */
    val byTrack: Array<List<Clip>> = Array(TRACKS) { t ->
        val list = clips.filter { it.track == t }.sortedBy { it.start }
        List(list.size) { i ->
            val c = list[i]
            val prev = list.getOrNull(i - 1); val next = list.getOrNull(i + 1)
            val xi = if (prev != null && prev.end == c.start) minOf(c.xfIn, prev.xfOut, c.length, prev.length) else 0L
            val xo = if (next != null && next.start == c.end) minOf(c.xfOut, next.xfIn, c.length, next.length) else 0L
            if (xi == c.xfIn && xo == c.xfOut) c else c.copy(xfIn = xi, xfOut = xo)
        }
    }

    val length: Long = clips.maxOfOrNull { it.end } ?: 0L

    fun find(id: Long): Clip? = clips.firstOrNull { it.id == id }

    /** Bloc collé juste avant / après sur la même piste. */
    fun prevOf(c: Clip): Clip? = byTrack[c.track].lastOrNull { it.end == c.start && it.id != c.id }
    fun nextOf(c: Clip): Clip? = byTrack[c.track].firstOrNull { it.start == c.end && it.id != c.id }

    fun clipAt(track: Int, pos: Long): Clip? =
        byTrack.getOrNull(track)?.firstOrNull { pos >= it.start && pos < it.end }

    companion object {
        const val TRACKS = 4
        val EMPTY = Tape(emptyList())
    }
}

/** Opérations d'édition pures (renvoient une nouvelle bande). */
object TapeOps {

    /** Efface [s, e) sur une piste, en découpant les blocs qui débordent. */
    fun clearRange(tape: Tape, track: Int, s: Long, e: Long, ids: () -> Long, except: Long = -1): Tape {
        if (e <= s) return tape
        val out = ArrayList<Clip>(tape.clips.size + 1)
        for (c in tape.clips) {
            if (c.track != track || c.id == except || c.end <= s || c.start >= e) {
                out.add(c); continue
            }
            if (c.start < s) out.add(c.sub(c.start, s, ids()))
            if (c.end > e) out.add(c.sub(e, c.end, ids()))
        }
        return Tape(out)
    }

    /** Pose un bloc en écrasant ce qu'il recouvre (comportement bande). */
    fun place(tape: Tape, clip: Clip, ids: () -> Long): Tape {
        val cleared = clearRange(tape, clip.track, clip.start, clip.end, ids, except = clip.id)
        return Tape(cleared.clips.filter { it.id != clip.id } + clip)
    }

    fun remove(tape: Tape, id: Long): Tape = Tape(tape.clips.filter { it.id != id })

    fun replace(tape: Tape, clip: Clip): Tape = Tape(tape.clips.map { if (it.id == clip.id) clip else it })

    fun split(tape: Tape, id: Long, at: Long, ids: () -> Long): Tape {
        val c = tape.find(id) ?: return tape
        if (at <= c.start || at >= c.end) return tape
        val left = c.sub(c.start, at, ids())
        val right = c.sub(at, c.end, ids())
        return Tape(tape.clips.filter { it.id != id } + left + right)
    }

    /** Coupe tous les blocs traversés par la tête de lecture. */
    fun splitAll(tape: Tape, at: Long, ids: () -> Long): Tape {
        var t = tape
        for (c in tape.clips) if (at > c.start && at < c.end) t = split(t, c.id, at, ids)
        return t
    }
}
