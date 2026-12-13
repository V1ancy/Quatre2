package app.quatre.audio

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Projets stockés dans filesDir/projects/<nom>/ : project.json + buffers/<id>.f32 */
class ProjectStore(private val ctx: Context) {

    private val root = File(ctx.filesDir, "projects").apply { mkdirs() }

    fun list(): List<String> =
        root.listFiles()?.filter { File(it, "project.json").exists() }
            ?.sortedByDescending { File(it, "project.json").lastModified() }
            ?.map { it.name } ?: emptyList()

    fun exists(name: String) = File(root, "$name/project.json").exists()

    fun delete(name: String) { File(root, name).deleteRecursively() }

    fun rename(from: String, to: String): Boolean = File(root, from).renameTo(File(root, to))

    fun save(name: String, e: Engine) {
        val dir = File(root, name).apply { mkdirs() }
        val bufDir = File(dir, "buffers").apply { mkdirs() }
        val tape = e.tape
        val used = (tape.clips.map { it.bufferId } + e.pads.pads.filter { it.type == Pad.SAMPLE && it.length > 0 }.map { it.bufferId }).toSet()

        for (id in used) {
            val f = File(bufDir, "$id.f32")
            if (f.exists()) continue
            val data = e.buffers[id] ?: continue
            BufferedOutputStream(FileOutputStream(f), 1 shl 16).use { os ->
                val bb = ByteBuffer.allocate(4 * 8192).order(ByteOrder.LITTLE_ENDIAN)
                var i = 0
                while (i < data.size) {
                    bb.clear()
                    val n = minOf(8192, data.size - i)
                    for (k in 0 until n) bb.putFloat(data[i + k])
                    os.write(bb.array(), 0, n * 4); i += n
                }
            }
        }
        // ménage : buffers plus référencés
        bufDir.listFiles()?.forEach { f -> if (f.nameWithoutExtension.toIntOrNull() !in used) f.delete() }

        val j = JSONObject()
        j.put("version", 1)
        j.put("sampleRate", e.sampleRate)
        j.put("bpm", e.bpm); j.put("beatsPerBar", e.beatsPerBar)
        j.put("loopOn", e.loopOn); j.put("loopStart", e.loopStart); j.put("loopEnd", e.loopEnd)
        j.put("punchOn", e.punchOn); j.put("punchIn", e.punchIn); j.put("punchOut", e.punchOut)
        j.put("speed", e.speed); j.put("masterGain", e.masterGain.toDouble())
        j.put("position", e.position)
        val tracks = JSONArray()
        for (t in 0 until Tape.TRACKS) tracks.put(JSONObject().apply {
            put("gain", e.trackGain[t].toDouble()); put("pan", e.trackPan[t].toDouble())
            put("mute", e.trackMute[t]); put("solo", e.trackSolo[t])
            put("armed", e.trackArmed[t]); put("input", e.trackInput[t])
            put("tilt", e.trackTilt[t].toDouble()); put("fxIn", e.trackFx[t])
        })
        j.put("mojo", JSONObject().apply {
            val m = e.mojo
            put("on", m.enabled); put("sat", m.sat.toDouble())
            put("comp", m.comp.toDouble()); put("wear", m.wear.toDouble()); put("wow", m.wow.toDouble()); put("print", m.print.toDouble())
        })
        j.put("fx", JSONArray().apply {
            for (s in arrayOf(e.fxA, e.fxB)) put(JSONObject().apply {
                put("type", s.type); put("p1", s.p1.toDouble()); put("p2", s.p2.toDouble()); put("mix", s.mix.toDouble())
            })
        })
        j.put("tracks", tracks)
        val clips = JSONArray()
        for (c in tape.clips) clips.put(JSONObject().apply {
            put("id", c.id); put("track", c.track); put("buffer", c.bufferId)
            put("start", c.start); put("offset", c.offset); put("length", c.length)
            put("gain", c.gain.toDouble()); put("reversed", c.reversed)
            put("stretch", c.stretch); put("mode", c.mode); put("pitch", c.pitch)
            put("grainMs", c.grainMs); put("flux", c.flux)
            put("fadeIn", c.fadeIn); put("fadeOut", c.fadeOut)
            put("xfIn", c.xfIn); put("xfOut", c.xfOut)
        })
        j.put("clips", clips)
        j.put("pads", JSONArray().apply {
            for (p in e.pads.pads) put(JSONObject().apply {
                put("type", p.type); put("name", p.name); put("buffer", p.bufferId); put("offset", p.offset); put("length", p.length)
                put("mode", p.mode); put("repeat", p.repeat); put("reversed", p.reversed); put("pitch", p.pitch)
                put("fx", p.fx); put("res", p.res.toDouble())
            })
        })
        val tmp = File(dir, "project.json.tmp")
        tmp.writeText(j.toString())
        tmp.renameTo(File(dir, "project.json"))
    }

    fun load(name: String, e: Engine): Boolean {
        val dir = File(root, name)
        val pf = File(dir, "project.json")
        if (!pf.exists()) return false
        val j = JSONObject(pf.readText())
        val srcRate = j.optInt("sampleRate", e.sampleRate)
        val ratio = e.sampleRate.toDouble() / srcRate
        fun conv(v: Long) = if (srcRate == e.sampleRate) v else (v * ratio).toLong()

        e.resetAll()
        e.bpm = j.optDouble("bpm", 120.0); e.beatsPerBar = j.optInt("beatsPerBar", 4)
        e.loopOn = j.optBoolean("loopOn"); e.loopStart = conv(j.optLong("loopStart")); e.loopEnd = conv(j.optLong("loopEnd"))
        e.punchOn = j.optBoolean("punchOn"); e.punchIn = conv(j.optLong("punchIn")); e.punchOut = conv(j.optLong("punchOut"))
        e.speed = j.optDouble("speed", 1.0); e.masterGain = j.optDouble("masterGain", 1.0).toFloat()
        val tracks = j.optJSONArray("tracks")
        if (tracks != null) for (t in 0 until minOf(Tape.TRACKS, tracks.length())) {
            val o = tracks.getJSONObject(t)
            e.trackGain[t] = o.optDouble("gain", 0.8).toFloat(); e.trackPan[t] = o.optDouble("pan", 0.0).toFloat()
            e.trackMute[t] = o.optBoolean("mute"); e.trackSolo[t] = o.optBoolean("solo")
            e.trackArmed[t] = o.optBoolean("armed", t == 0); e.trackInput[t] = o.optInt("input", 2)
            e.trackTilt[t] = o.optDouble("tilt", 0.0).toFloat()
            e.trackFx[t] = o.optInt("fxIn", if (o.optBoolean("fxA")) 1 else if (o.optBoolean("fxB")) 2 else 0)
        }
        j.optJSONObject("mojo").let { o ->
            val m = e.mojo
            m.enabled = o?.optBoolean("on", false) ?: false
            if (o != null) {
                m.sat = o.optDouble("sat", 0.5).toFloat()
                m.comp = o.optDouble("comp", 0.5).toFloat(); m.wear = o.optDouble("wear", 0.3).toFloat()
                m.wow = o.optDouble("wow", 0.4).toFloat(); m.print = o.optDouble("print", 0.0).toFloat()
            }
        }
        j.optJSONArray("fx")?.let { fx ->
            arrayOf(e.fxA, e.fxB).forEachIndexed { i, s ->
                val o = fx.optJSONObject(i) ?: return@forEachIndexed
                s.type = o.optInt("type", s.type); s.p1 = o.optDouble("p1", s.p1.toDouble()).toFloat()
                s.p2 = o.optDouble("p2", s.p2.toDouble()).toFloat(); s.mix = o.optDouble("mix", s.mix.toDouble()).toFloat()
            }
        }

        val bufDir = File(dir, "buffers")
        val clips = ArrayList<Clip>()
        var maxId = 0L
        val arr = j.optJSONArray("clips") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val bid = o.getInt("buffer")
            if (e.buffers[bid] == null) {
                val f = File(bufDir, "$bid.f32")
                if (!f.exists()) continue
                var data = readFloats(f)
                if (srcRate != e.sampleRate) data = Dsp.resample(data, (data.size * ratio).toInt())
                e.addBuffer(data, bid)
            }
            val c = Clip(
                id = o.getLong("id"), track = o.getInt("track"), bufferId = bid,
                start = conv(o.getLong("start")), offset = o.getDouble("offset") * ratio, length = conv(o.getLong("length")),
                gain = o.optDouble("gain", 1.0).toFloat(), reversed = o.optBoolean("reversed"),
                stretch = o.optDouble("stretch", 1.0), mode = o.optInt("mode", Clip.MODE_TAPE),
                pitch = o.optDouble("pitch", 0.0), grainMs = o.optDouble("grainMs", 80.0), flux = o.optDouble("flux", 0.0),
                fadeIn = conv(o.optLong("fadeIn", 0)), fadeOut = conv(o.optLong("fadeOut", 0)),
                xfIn = conv(o.optLong("xfIn", 0)), xfOut = conv(o.optLong("xfOut", 0)),
            )
            clips.add(c); maxId = maxOf(maxId, c.id)
        }
        // pads
        val padArr = j.optJSONArray("pads")
        val pads = Array(Pad.COUNT) { Pad() }
        if (padArr != null) for (i in 0 until minOf(Pad.COUNT, padArr.length())) {
            val o = padArr.getJSONObject(i)
            val type = o.optInt("type", Pad.EMPTY)
            val bid = o.optInt("buffer")
            if (type == Pad.SAMPLE && e.buffers[bid] == null) {
                val f = File(bufDir, "$bid.f32")
                if (f.exists()) {
                    var data = readFloats(f)
                    if (srcRate != e.sampleRate) data = Dsp.resample(data, (data.size * ratio).toInt())
                    e.addBuffer(data, bid)
                }
            }
            pads[i] = Pad(type = type, name = o.optString("name"), bufferId = bid, offset = conv(o.optLong("offset")),
                length = conv(o.optLong("length")), mode = o.optInt("mode", Pad.GATE), repeat = o.optInt("repeat"),
                reversed = o.optBoolean("reversed"), pitch = o.optInt("pitch"), fx = o.optInt("fx"), res = o.optDouble("res", 0.6).toFloat())
            if (pads[i].type == Pad.SAMPLE && e.buffers[bid] == null) pads[i] = Pad()
        }
        e.pads.pads = pads
        e.loadState(Tape(clips), maxId)
        e.seek(conv(j.optDouble("position", 0.0).toLong()).toDouble())
        return true
    }

    private fun readFloats(f: File): FloatArray {
        FileChannel.open(f.toPath()).use { ch ->
            val bb = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size()).order(ByteOrder.LITTLE_ENDIAN)
            val fb = bb.asFloatBuffer()
            val out = FloatArray(fb.remaining())
            fb.get(out)
            return out
        }
    }

    /** Écrit un WAV dans Téléchargements/Quatre/ (pas de permission nécessaire depuis Android 10). */
    fun exportWav(fileName: String, data: FloatArray, channels: Int, sampleRate: Int): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Quatre")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        resolver.openOutputStream(uri)?.use { os ->
            Dsp.writeWavFloat(BufferedOutputStream(os, 1 shl 16), data, channels, sampleRate)
        } ?: return false
        values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return true
    }
}
