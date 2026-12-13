package app.quatre.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object Dsp {

    /** Rééchantillonnage linéaire vers une longueur donnée. */
    fun resample(src: FloatArray, outLen: Int): FloatArray {
        if (src.isEmpty() || outLen <= 0) return FloatArray(0)
        if (src.size == 1) return FloatArray(outLen) { src[0] }
        val step = (src.size - 1).toDouble() / max(1, outLen - 1)
        return FloatArray(outLen) { i ->
            val x = i * step
            val i0 = x.toInt().coerceAtMost(src.size - 1)
            val i1 = min(i0 + 1, src.size - 1)
            val f = (x - i0).toFloat()
            src[i0] + (src[i1] - src[i0]) * f
        }
    }

    /** Crêtes (max abs) par blocs de `hop` frames, pour l'affichage des formes d'onde. */
    fun peaks(buf: FloatArray, hop: Int): FloatArray {
        val n = (buf.size + hop - 1) / hop
        val out = FloatArray(n)
        for (b in 0 until n) {
            var m = 0f
            val s = b * hop; val e = min(buf.size, s + hop)
            for (i in s until e) m = max(m, abs(buf[i]))
            out[b] = m
        }
        return out
    }

    /** WAV 32 bits flottant (format 3). `data` est entrelacé si channels > 1. */
    fun writeWavFloat(os: OutputStream, data: FloatArray, channels: Int, sampleRate: Int) {
        val dataBytes = data.size * 4
        val h = ByteBuffer.allocate(58).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(50 + dataBytes)
        h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(18)
        h.putShort(3); h.putShort(channels.toShort())
        h.putInt(sampleRate); h.putInt(sampleRate * channels * 4)
        h.putShort((channels * 4).toShort()); h.putShort(32); h.putShort(0)
        h.put("fact".toByteArray()); h.putInt(4); h.putInt(data.size / channels)
        h.put("data".toByteArray()); h.putInt(dataBytes)
        os.write(h.array())
        val chunk = ByteBuffer.allocate(4 * 8192).order(ByteOrder.LITTLE_ENDIAN)
        var i = 0
        while (i < data.size) {
            chunk.clear()
            val n = min(8192, data.size - i)
            for (k in 0 until n) chunk.putFloat(data[i + k])
            os.write(chunk.array(), 0, n * 4)
            i += n
        }
        os.flush()
    }

    /**
     * Décode n'importe quel fichier audio lisible par Android (wav 8/16/24/32 bits, mp3, aac, flac, ogg…)
     * en mono flottant au taux demandé. Mémoire contenue (un seul tableau qui grandit),
     * et abandon propre si le décodeur ne produit plus rien.
     */
    fun decodeToMono(ctx: Context, uri: Uri, targetRate: Int, onProgress: ((Float) -> Unit)? = null): FloatArray {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            var trackIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { trackIdx = i; fmt = f; break }
            }
            if (trackIdx < 0 || fmt == null) throw IllegalStateException("aucune piste audio dans ce fichier")
            ex.selectTrack(trackIdx)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var srcRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var encoding = if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                           else AudioFormat.ENCODING_PCM_16BIT

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            // estimation de la taille finale pour éviter les recopies
            var mono = FloatArray(if (durUs > 0) (durUs * srcRate / 1_000_000L + 4096).toInt().coerceAtMost(200_000_000) else srcRate * 30)
            var total = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var lastProgress = System.currentTimeMillis()
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val ii = codec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val ib = codec.getInputBuffer(ii)!!
                            val n = ex.readSampleData(ib, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                            } else {
                                codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance()
                            }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 10_000)
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val of = codec.outputFormat
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } else if (oi >= 0) {
                        val ob = codec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val bps = when (encoding) {
                            AudioFormat.ENCODING_PCM_8BIT -> 1
                            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                            else -> 2
                        }
                        val frames = info.size / (bps * channels)
                        if (total + frames > mono.size) mono = mono.copyOf(max(mono.size * 3 / 2, total + frames + srcRate))
                        val base = info.offset
                        for (f in 0 until frames) {
                            var sum = 0f
                            for (c in 0 until channels) {
                                val o = base + (f * channels + c) * bps
                                sum += when (encoding) {
                                    AudioFormat.ENCODING_PCM_8BIT -> ((ob.get(o).toInt() and 0xFF) - 128) / 128f
                                    AudioFormat.ENCODING_PCM_FLOAT -> ob.getFloat(o)
                                    AudioFormat.ENCODING_PCM_32BIT -> ob.getInt(o) / 2147483648f
                                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                                        val v = (ob.get(o).toInt() and 0xFF) or ((ob.get(o + 1).toInt() and 0xFF) shl 8) or (ob.get(o + 2).toInt() shl 16)
                                        v / 8388608f
                                    }
                                    else -> ob.getShort(o) / 32768f
                                }
                            }
                            mono[total + f] = sum / channels
                        }
                        total += frames
                        codec.releaseOutputBuffer(oi, false)
                        if (frames > 0) lastProgress = System.currentTimeMillis()
                        if (durUs > 0) onProgress?.invoke((total.toDouble() / (durUs * srcRate / 1e6)).toFloat().coerceIn(0f, 1f))
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    if (System.currentTimeMillis() - lastProgress > 8000) {
                        if (total > 0) break     // décodeur bloqué en fin de fichier : on garde ce qu'on a
                        throw IllegalStateException("le décodeur ne répond pas")
                    }
                }
            } finally {
                try { codec.stop() } catch (_: Exception) {}
                codec.release()
            }
            if (total == 0) throw IllegalStateException("fichier vide ou illisible")
            var out = if (total == mono.size) mono else mono.copyOf(total)
            if (srcRate != targetRate) {
                if (srcRate > targetRate) lowpassInPlace(out, 0.45 * targetRate, srcRate)   // anti-repliement
                out = resample(out, (out.size.toLong() * targetRate / srcRate).toInt())
            }
            return out
        } finally {
            ex.release()
        }
    }

    /** Passe-bas 2 pôles (deux passes de 1 pôle), sur place. */
    private fun lowpassInPlace(a: FloatArray, fc: Double, sr: Int) {
        val c = (1 - Math.exp(-2 * Math.PI * fc / sr)).toFloat()
        var s1 = 0f; var s2 = 0f
        for (i in a.indices) { s1 += (a[i] - s1) * c; s2 += (s1 - s2) * c; a[i] = s2 }
    }
}
