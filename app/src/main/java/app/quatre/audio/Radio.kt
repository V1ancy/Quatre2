package app.quatre.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteOrder

/** Une station de l'annuaire Radio Browser. */
data class Station(
    val uuid: String, val name: String, val url: String, val country: String, val tags: String, val codec: String, val bitrate: Int,
    val lat: Double = Double.NaN, val lon: Double = Double.NaN, val clicks: Int = 0,
) {
    val hasGeo: Boolean get() = !lat.isNaN() && !lon.isNaN()
    fun toJson() = JSONObject().apply {
        put("uuid", uuid); put("name", name); put("url", url); put("country", country)
        put("tags", tags); put("codec", codec); put("bitrate", bitrate)
        if (hasGeo) { put("geo_lat", lat); put("geo_long", lon) }
    }
    /** Le mot-clé apparaît dans le nom, les styles ou le pays. */
    fun matches(k: String): Boolean = k.isBlank() || name.contains(k, true) || tags.contains(k, true) || country.contains(k, true)
    val subtitle: String get() = listOf(country, tags.split(',').take(3).joinToString(", "), if (bitrate > 0) "$bitrate kb/s" else "")
        .filter { it.isNotBlank() }.joinToString(" · ")

    companion object {
        fun fromJson(o: JSONObject) = Station(
            o.optString("stationuuid", o.optString("uuid")), o.optString("name").trim(),
            o.optString("url_resolved", o.optString("url")), o.optString("country"),
            o.optString("tags"), o.optString("codec"), o.optInt("bitrate"),
            if (o.isNull("geo_lat")) Double.NaN else o.optDouble("geo_lat", Double.NaN),
            if (o.isNull("geo_long")) Double.NaN else o.optDouble("geo_long", Double.NaN),
            o.optInt("clickcount"),
        )
    }
}

/** Client minimal de l'annuaire libre Radio Browser (https://www.radio-browser.info). */
object RadioBrowser {
    private val servers = listOf("de1.api.radio-browser.info", "fi1.api.radio-browser.info", "nl1.api.radio-browser.info", "at1.api.radio-browser.info")
    enum class By(val param: String) { NAME("name"), TAG("tag"), COUNTRY("country") }

    /** Recherche (bloquante : à appeler hors du thread UI). Ne garde que les flux MP3 / AAC lisibles. */
    fun search(query: String, by: By, limit: Int = 60): List<Station> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val path = "/json/stations/search?${by.param}=$q&limit=${limit * 2}&hidebroken=true&order=clickcount&reverse=true"
        var lastErr: Exception? = null
        for (host in servers) {
            try {
                val arr = JSONArray(get("https://$host$path"))
                val out = ArrayList<Station>()
                for (i in 0 until arr.length()) {
                    val s = Station.fromJson(arr.getJSONObject(i))
                    val c = s.codec.uppercase()
                    val playable = c.contains("MP3") || c.contains("AAC") || c.isBlank()
                    if (playable && s.url.startsWith("http") && !s.url.contains(".m3u8") && s.name.isNotBlank()) out.add(s)
                    if (out.size >= limit) break
                }
                return out
            } catch (e: Exception) { lastErr = e }
        }
        throw lastErr ?: IllegalStateException("annuaire injoignable")
    }

    /**
     * Recherche par mot-clé unique : cherche à la fois dans les noms, les styles et les pays,
     * fusionne et trie par popularité. Mot-clé vide = les stations les plus écoutées.
     */
    fun keyword(k: String, geoOnly: Boolean = false, limit: Int = 80): List<Station> {
        val q = k.trim()
        val geo = if (geoOnly) "&has_geo_info=true" else ""
        val params = if (q.isEmpty()) listOf("") else listOf("name", "tag", "country").map { "$it=${URLEncoder.encode(q, "UTF-8")}" }
        val results = java.util.concurrent.ConcurrentHashMap<String, Station>()
        val threads = params.map { p ->
            Thread {
                try {
                    val path = "/json/stations/search?$p$geo&limit=$limit&hidebroken=true&order=clickcount&reverse=true"
                    for (s in fetch(path)) results.putIfAbsent(s.uuid, s)
                } catch (_: Exception) {}
            }.also { it.start() }
        }
        threads.forEach { it.join(12000) }
        if (results.isEmpty() && q.isNotEmpty()) throw IllegalStateException("rien trouvé ou annuaire injoignable")
        return results.values.sortedByDescending { it.clicks }.take(if (geoOnly) limit else limit)
    }

    private fun fetch(path: String): List<Station> {
        var lastErr: Exception? = null
        for (host in servers) {
            try {
                val arr = JSONArray(get("https://$host$path"))
                val out = ArrayList<Station>(arr.length())
                for (i in 0 until arr.length()) {
                    val s = Station.fromJson(arr.getJSONObject(i))
                    val c = s.codec.uppercase()
                    val playable = c.contains("MP3") || c.contains("AAC") || c.isBlank()
                    if (playable && s.url.startsWith("http") && !s.url.contains(".m3u8") && s.name.isNotBlank()) out.add(s)
                }
                return out
            } catch (e: Exception) { lastErr = e }
        }
        throw lastErr ?: IllegalStateException("annuaire injoignable")
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "Quatre/0.1 (Android)")
        try { return c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
    }
}

/**
 * Tampon circulaire stéréo, un producteur (le décodeur radio) et un consommateur (le thread audio),
 * sans verrou.
 */
class StereoRing(capacityFrames: Int) {
    private val cap = capacityFrames
    private val buf = FloatArray(cap * 2)
    @Volatile private var w = 0L
    @Volatile private var r = 0L
    val available: Int get() = (w - r).toInt()
    val free: Int get() = cap - available

    fun write(l: Float, rr: Float): Boolean {
        if (w - r >= cap) return false
        val i = (w % cap).toInt() * 2
        buf[i] = l; buf[i + 1] = rr
        w++
        return true
    }

    /** Lit une frame dans out[0..1] ; false si vide. */
    fun read(out: FloatArray): Boolean {
        if (r >= w) return false
        val i = (r % cap).toInt() * 2
        out[0] = buf[i]; out[1] = buf[i + 1]
        r++
        return true
    }

    /** Demande de vidage : exécutée par le lecteur (thread audio), pour ne jamais écrire r depuis deux threads. */
    @Volatile var flushRequested = false
    fun clear() { flushRequested = true }
    /** À appeler côté lecteur uniquement. */
    fun consumeFlush() { if (flushRequested) { r = w; flushRequested = false } }
}

/**
 * Source de données pour MediaExtractor alimentée par notre propre connexion HTTP :
 * démarrage bien plus rapide que de laisser l'extracteur ouvrir le flux lui-même,
 * et mémoire bornée (on ne garde qu'une fenêtre glissante du flux).
 */
/** Ouvre un flux HTTP en suivant les redirections à la main (y compris http → https). */
internal fun openStream(start: String): HttpURLConnection {
        var u = start
        repeat(6) {
            val c = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000; readTimeout = 10000
                setRequestProperty("User-Agent", "Quatre/0.1 (Android)")
                setRequestProperty("Icy-MetaData", "0")
                instanceFollowRedirects = false
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IllegalStateException("redirection vide")
                c.disconnect()
                u = URL(URL(u), loc).toString()
            } else if (code >= 400) {
                c.disconnect(); throw IllegalStateException("station indisponible ($code)")
            } else return c
        }
        throw IllegalStateException("trop de redirections")
}

private class HttpStreamSource(url: String) : MediaDataSource() {
    private val conn: HttpURLConnection = openStream(url)
    private val input = conn.inputStream
    private val window = 1 shl 21               // 2 Mo de fenêtre
    private val buf = ByteArray(window)
    private var start = 0L                      // position (dans le flux) du premier octet gardé
    private var end = 0L                        // position du prochain octet à lire du réseau
    @Volatile var closed = false

    /** Lit le réseau jusqu'à avoir `pos` disponible. */
    private fun fillTo(pos: Long): Boolean {
        val tmp = ByteArray(8192)
        while (end < pos && !closed) {
            val n = input.read(tmp)
            if (n < 0) return false
            for (i in 0 until n) buf[((end + i) % window).toInt()] = tmp[i]
            end += n
            if (end - start > window) start = end - window
        }
        return end >= pos
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed || size == 0) return if (size == 0) 0 else -1
        if (position < start) return -1                      // trop ancien : sorti de la fenêtre
        if (!fillTo(position + 1)) return -1
        fillTo(minOf(position + size, end + 8192))           // essaie d'avoir tout, sans bloquer trop
        val avail = (end - position).coerceAtMost(size.toLong()).toInt()
        for (i in 0 until avail) buffer[offset + i] = buf[((position + i) % window).toInt()]
        return avail
    }

    override fun getSize(): Long = -1
    override fun close() { closed = true; try { input.close() } catch (_: Exception) {}; conn.disconnect() }
}

/**
 * Lecteur de flux radio : décode le flux (MP3 / AAC), le rééchantillonne au taux du moteur
 * et le pousse dans un StereoRing au rythme du temps réel.
 */
class RadioPlayer(private val targetRate: Int) {
    val ring = StereoRing(targetRate * 4)
    @Volatile var station: Station? = null
        private set
    @Volatile var buffering = false
        private set
    /** Le flux a produit du son (pour arrêter le souffle de changement de station). */
    @Volatile var started = false
        private set
    var onError: ((String) -> Unit)? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var gen = 0

    fun play(s: Station) {
        stop()
        station = s
        val myGen = ++gen
        thread = Thread({ runStream(s, myGen) }, "quatre-radio").also { it.start() }
    }

    @Volatile private var currentSource: HttpStreamSource? = null

    fun stop() {
        gen++
        currentSource?.close(); currentSource = null
        thread?.interrupt()
        thread = null
        station = null
        ring.clear()
    }

    private fun runStream(s: Station, myGen: Int) {
        var attempts = 0
        while (myGen == gen && attempts < 3) {
            try {
                decode(s, myGen)
                attempts = 0     // fin de flux propre : on se reconnecte
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                attempts++
                if (attempts >= 3 && myGen == gen) onError?.invoke(e.message ?: "flux illisible")
                try { Thread.sleep(800) } catch (_: InterruptedException) { return }
            }
        }
    }

    // ------------------------------------------------------------------ décodage direct (démarrage immédiat)
    /**
     * Lit le flux et le découpe nous-mêmes en trames MP3 ou AAC (ADTS), envoyées directement au décodeur :
     * pas d'analyse préalable du flux, le son arrive dès les premières trames.
     * Renvoie false si le flux n'est ni MP3 ni ADTS (on passera alors par MediaExtractor).
     */
    private fun decodeDirect(s: Station, myGen: Int): Boolean {
        buffering = true
        val conn = openStream(s.url)
        val input = conn.inputStream
        val buf = ByteArray(1 shl 16)
        var len = 0
        var codec: MediaCodec? = null
        var isAdts = false
        val info = MediaCodec.BufferInfo()
        var phase = 0.0; var prevL = 0f; var prevR = 0f
        var srcRate = 44100; var channels = 2; var encoding = AudioFormat.ENCODING_PCM_16BIT
        var pts = 0L
        started = false
        try {
            while (myGen == gen) {
                val n = input.read(buf, len, buf.size - len)
                if (n < 0) return true
                len += n
                var i = 0
                while (myGen == gen) {
                    // cherche une synchro
                    while (i + 7 < len && !((buf[i].toInt() and 0xFF) == 0xFF && (buf[i + 1].toInt() and 0xE0) == 0xE0)) i++
                    if (i + 7 >= len) break
                    val h = parseHeader(buf, i)
                    if (h == null) { i++; continue }
                    if (i + h.size > len) break                     // trame incomplète : on attend la suite
                    // vérifie qu'une trame suit (évite les fausses synchros) tant que le décodeur n'est pas lancé
                    if (codec == null) {
                        if (i + h.size + 4 > len) break
                        val h2 = parseHeader(buf, i + h.size)
                        if (h2 == null || h2.adts != h.adts || h2.rate != h.rate) { i++; continue }
                        isAdts = h.adts
                        val fmt = if (isAdts) MediaFormat.createAudioFormat("audio/mp4a-latm", h.rate, h.channels).apply {
                            setInteger(MediaFormat.KEY_IS_ADTS, 1)
                        } else MediaFormat.createAudioFormat("audio/mpeg", h.rate, h.channels)
                        fmt.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
                        codec.configure(fmt, null, null, 0); codec.start()
                        srcRate = h.rate; channels = h.channels
                    }
                    if (h.adts != isAdts) { i++; continue }
                    // envoie la trame
                    val c = codec!!
                    var ii = c.dequeueInputBuffer(20_000)
                    while (ii < 0 && myGen == gen) { drain(c, info, myGen); ii = c.dequeueInputBuffer(20_000) }
                    if (myGen != gen) return true
                    val ib = c.getInputBuffer(ii)!!
                    ib.clear(); ib.put(buf, i, h.size)
                    c.queueInputBuffer(ii, 0, h.size, pts, 0)
                    pts += 1_000_000L * h.samples / h.rate
                    i += h.size
                    drain(c, info, myGen)
                }
                // garde le reste non traité au début du tampon
                if (i > 0) { System.arraycopy(buf, i, buf, 0, len - i); len -= i }
                if (len == buf.size) len = 0                          // rien de valide dans 64 Ko : on repart
                if (codec == null && pts == 0L && totalScanned(n) > 256 * 1024) return false
            }
            return true
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release()
            try { input.close() } catch (_: Exception) {}
            conn.disconnect()
        }
    }

    private var scanned = 0L
    private fun totalScanned(n: Int): Long { scanned += n; return scanned }

    // état du rééchantillonneur du décodage direct
    private var dPhase = 0.0; private var dPrevL = 0f; private var dPrevR = 0f

    /** Vide les sorties disponibles du décodeur vers le tampon circulaire (rééchantillonné). */
    private fun drain(c: MediaCodec, info: MediaCodec.BufferInfo, myGen: Int) {
        while (myGen == gen) {
            val oi = c.dequeueOutputBuffer(info, 0)
            if (oi < 0) return
            val of = c.getOutputFormat(oi)
            val ch = if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val rate = if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) of.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val enc = if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) of.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            val ob = c.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
            val bps = if (enc == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val frames = info.size / (bps * ch.coerceAtLeast(1))
            if (frames > 0) started = true
            val step = rate.toDouble() / targetRate
            for (f in 0 until frames) {
                val o = info.offset + f * ch * bps
                val l: Float; val r: Float
                if (bps == 4) { l = ob.getFloat(o); r = if (ch > 1) ob.getFloat(o + 4) else l }
                else { l = ob.getShort(o) / 32768f; r = if (ch > 1) ob.getShort(o + 2) / 32768f else l }
                while (dPhase < 1.0) {
                    val fr = dPhase.toFloat()
                    while (!ring.write(dPrevL + (l - dPrevL) * fr, dPrevR + (r - dPrevR) * fr)) {
                        if (myGen != gen) { c.releaseOutputBuffer(oi, false); return }
                        Thread.sleep(15)
                    }
                    dPhase += step
                }
                dPhase -= 1.0
                dPrevL = l; dPrevR = r
            }
            c.releaseOutputBuffer(oi, false)
            if (ring.available > targetRate / 4) buffering = false
        }
    }

    private class Hdr(val adts: Boolean, val size: Int, val rate: Int, val channels: Int, val samples: Int)

    /** En-tête MP3 (couche III) ou AAC ADTS à la position i, ou null. */
    private fun parseHeader(b: ByteArray, i: Int): Hdr? {
        val b1 = b[i + 1].toInt() and 0xFF; val b2 = b[i + 2].toInt() and 0xFF; val b3 = b[i + 3].toInt() and 0xFF
        val layer = (b1 shr 1) and 3
        if ((b1 and 0xF0) == 0xF0 && layer == 0) {
            // ADTS
            val srIdx = (b2 shr 2) and 0xF
            val rates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
            if (srIdx >= rates.size) return null
            val ch = ((b2 and 1) shl 2) or ((b3 shr 6) and 3)
            val b4 = b[i + 4].toInt() and 0xFF; val b5 = b[i + 5].toInt() and 0xFF
            val size = ((b3 and 3) shl 11) or (b4 shl 3) or (b5 shr 5)
            if (size < 7) return null
            return Hdr(true, size, rates[srIdx], if (ch == 0) 2 else ch, 1024)
        }
        if (layer != 1) return null                                     // couche III seulement
        val ver = (b1 shr 3) and 3                                      // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
        if (ver == 1) return null
        val brIdx = (b2 shr 4) and 0xF; val srIdx = (b2 shr 2) and 3
        if (brIdx == 0 || brIdx == 15 || srIdx == 3) return null
        val br1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        val br2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
        val sr1 = intArrayOf(44100, 48000, 32000)
        val mpeg1 = ver == 3
        val bitrate = (if (mpeg1) br1[brIdx] else br2[brIdx]) * 1000
        val rate = sr1[srIdx] / (if (mpeg1) 1 else if (ver == 2) 2 else 4)
        val pad = (b2 shr 1) and 1
        val size = (if (mpeg1) 144 else 72) * bitrate / rate + pad
        val ch = if (((b3 shr 6) and 3) == 3) 1 else 2
        return Hdr(false, size, rate, ch, if (mpeg1) 1152 else 576)
    }

    private fun decode(s: Station, myGen: Int) {
        // d'abord le décodage direct (rapide) ; si le flux n'est ni MP3 ni AAC/ADTS, MediaExtractor
        scanned = 0; dPhase = 0.0; dPrevL = 0f; dPrevR = 0f
        if (decodeDirect(s, myGen)) return
        decodeWithExtractor(s, myGen)
    }

    private fun decodeWithExtractor(s: Station, myGen: Int) {
        buffering = true
        val ex = MediaExtractor()
        val src = HttpStreamSource(s.url)   // peut lever une exception (station indisponible) : gérée par runStream
        currentSource = src
        try { ex.setDataSource(src) }
        catch (e: IllegalStateException) { src.close(); throw e }
        catch (e: Exception) {
            // repli : laisser Android ouvrir le flux lui-même
            src.close()
            ex.setDataSource(s.url, mapOf("User-Agent" to "Quatre/0.1 (Android)", "Icy-MetaData" to "0"))
        }
        var idx = -1; var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { idx = i; fmt = f; break }
        }
        if (idx < 0 || fmt == null) { ex.release(); throw IllegalStateException("pas de flux audio") }
        ex.selectTrack(idx)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        // on impose du PCM 16 bits en sortie : format connu, pas de mauvaise interprétation
        fmt.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        try { codec.configure(fmt, null, null, 0) }
        catch (e: Exception) { fmt.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT); codec.configure(ex.getTrackFormat(idx), null, null, 0) }
        codec.start()
        var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var srcRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        val info = MediaCodec.BufferInfo()
        // rééchantillonneur linéaire en continu
        var phase = 0.0
        var prevL = 0f; var prevR = 0f
        var inputDone = false
        started = false
        try {
            while (myGen == gen) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(ii)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else if (oi >= 0) {
                    // format réel de CE tampon (au cas où le changement de format aurait été manqué)
                    val of = codec.getOutputFormat(oi)
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    val ob = codec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
                    val bps = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                    channels = channels.coerceAtLeast(1)
                    val frames = info.size / (bps * channels)
                    if (frames > 0) started = true
                    val step = srcRate.toDouble() / targetRate
                    for (f in 0 until frames) {
                        val o = info.offset + f * channels * bps
                        val l: Float; val r: Float
                        if (bps == 4) { l = ob.getFloat(o); r = if (channels > 1) ob.getFloat(o + 4) else l }
                        else { l = ob.getShort(o) / 32768f; r = if (channels > 1) ob.getShort(o + 2) / 32768f else l }
                        // produit les échantillons de sortie qui tombent entre prev et courant
                        while (phase < 1.0) {
                            val fr = phase.toFloat()
                            val ol = prevL + (l - prevL) * fr; val orr = prevR + (r - prevR) * fr
                            while (!ring.write(ol, orr)) {         // tampon plein : on attend le temps réel
                                if (myGen != gen) return
                                Thread.sleep(15)
                            }
                            phase += step
                        }
                        phase -= 1.0
                        prevL = l; prevR = r
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (ring.available > targetRate / 2) buffering = false
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release(); ex.release()
            try { src.close() } catch (_: Exception) {}
        }
    }
}
