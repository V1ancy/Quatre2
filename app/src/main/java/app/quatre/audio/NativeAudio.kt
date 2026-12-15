package app.quatre.audio

/** Entrée / sortie audio native (Oboe / AAudio). Si la bibliothèque ne charge pas, l'app garde l'ancien chemin Java. */
object NativeAudio {
    val available: Boolean = try { System.loadLibrary("quatreio"); true } catch (_: Throwable) { false }

    /** Canaux d'entrée (0 = sortie seule), ou -1 si la sortie n'a pas pu s'ouvrir. */
    external fun open(sampleRate: Int, withInput: Boolean, inputDeviceId: Int, unprocessed: Boolean): Int
    external fun start(): Boolean
    external fun pause()
    external fun close()
    /** Écrit n échantillons stéréo (attend la place). -1 = flux perdu. */
    external fun write(buf: FloatArray, n: Int): Int
    /** Lit jusqu'à max échantillons stéréo d'entrée déjà arrivés. */
    external fun read(buf: FloatArray, max: Int): Int
    external fun setTarget(frames: Int)
    external fun info(what: Int): Int

    const val SAMPLE_RATE = 0; const val BURST = 1; const val UNDERRUNS = 2; const val IN_OVERFLOWS = 3
    const val IN_BURST = 4; const val IN_DEVICE = 5; const val EXCLUSIVE = 6; const val OUT_DEVICE = 7
}
