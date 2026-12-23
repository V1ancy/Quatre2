package app.quatre.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Process
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Moteur « magnéto 4 pistes ».
 * Un seul thread audio fait lecture + enregistrement + mixage, frame par frame,
 * avec une vitesse de bande variable (varispeed, reverse, scrub, inertie moteur).
 */
class Engine(val sampleRate: Int, private val blockFrames: Int, private val unprocessedSource: Boolean) {

    // ---------------------------------------------------------------- bande & buffers
    @Volatile var tape: Tape = Tape.EMPTY
        private set
    val buffers = ConcurrentHashMap<Int, FloatArray>()
    private val nextBuffer = AtomicInteger(1)
    private val nextClip = AtomicLong(1)
    val newClipId: () -> Long = { nextClip.getAndIncrement() }

    private val editLock = Any()
    private val undoStack = ArrayDeque<Tape>()
    private val redoStack = ArrayDeque<Tape>()
    @Volatile var onTapeChanged: (() -> Unit)? = null

    fun addBuffer(data: FloatArray, id: Int = nextBuffer.getAndIncrement()): Int {
        buffers[id] = data
        if (id >= nextBuffer.get()) nextBuffer.set(id + 1)
        return id
    }

    fun edit(undoable: Boolean = true, f: (Tape) -> Tape) {
        synchronized(editLock) {
            val old = tape
            val n = f(old)
            if (n === old) return
            if (undoable) {
                undoStack.addLast(old)
                if (undoStack.size > 80) undoStack.removeFirst()
                redoStack.clear()
            }
            tape = n
        }
        onTapeChanged?.invoke()
    }

    /** Pour les réglages en direct : on édite sans historique, puis on enregistre l'état d'origine une fois. */
    fun pushUndo(before: Tape) {
        synchronized(editLock) {
            undoStack.addLast(before)
            if (undoStack.size > 80) undoStack.removeFirst()
            redoStack.clear()
        }
    }

    fun undo() {
        synchronized(editLock) {
            val prev = undoStack.removeLastOrNull() ?: return
            redoStack.addLast(tape); tape = prev
        }
        onTapeChanged?.invoke()
    }

    fun redo() {
        synchronized(editLock) {
            val next = redoStack.removeLastOrNull() ?: return
            undoStack.addLast(tape); tape = next
        }
        onTapeChanged?.invoke()
    }

    /** Remplace tout (chargement de projet). */
    fun loadState(newTape: Tape, maxClipId: Long) {
        synchronized(editLock) {
            undoStack.clear(); redoStack.clear()
            tape = newTape
            nextClip.set(max(nextClip.get(), maxClipId + 1))
        }
        onTapeChanged?.invoke()
    }

    fun resetAll() {
        synchronized(editLock) { undoStack.clear(); redoStack.clear(); tape = Tape.EMPTY }
        pads.pads = Array(Pad.COUNT) { Pad() }
        buffers.clear()
        seek(0.0)
        onTapeChanged?.invoke()
    }

    // ---------------------------------------------------------------- mixer
    val trackGain = FloatArray(Tape.TRACKS) { 0.8f }
    val trackPan = FloatArray(Tape.TRACKS) { 0f }          // -1..1
    val trackMute = BooleanArray(Tape.TRACKS)
    val trackSolo = BooleanArray(Tape.TRACKS)
    val trackArmed = BooleanArray(Tape.TRACKS).also { it[0] = true }
    val trackInput = IntArray(Tape.TRACKS) { 2 }            // 0 = gauche, 1 = droite, 2 = L+R
    val trackPeak = FloatArray(Tape.TRACKS)                 // lu par l'UI
    val trackTilt = FloatArray(Tape.TRACKS)                 // -1..1
    /** Pistes envoyées dans l'effet A / B (boutons A et B de chaque piste). */
    /** Entrée de chaque piste dans la chaîne A → B : 0 = direct, 1 = entre en A (puis B), 2 = entre en B. */
    val trackFx = IntArray(Tape.TRACKS)
    val fxA = FxSlot(sampleRate, FxSlot.REVERB).apply { mix = 0.35f }
    val fxB = FxSlot(sampleRate, FxSlot.DELAY).apply { p1 = 0.62f; p2 = 0.4f; mix = 0f }

    val mojo = Mojo(sampleRate)
    /** Mode PERFORM : 12 pads (samples ou effets). */
    val pads = PadEngine(this)
    /** Écoute d'un bloc seul (appui long), sans bouger la bande. */
    @Volatile private var auditionList: List<Clip>? = null
    @Volatile private var auditionPos = 0.0
    @Volatile var auditioning = false
        private set
    fun audition(c: Clip?) {
        if (c == null) { auditioning = false; auditionList = null; return }
        auditionPos = 0.0; auditionList = listOf(c); auditioning = true
    }

    /** Radio web : quand elle tourne, elle remplace l'entrée (et passe toujours dans la sortie pour qu'on l'entende). */
    val radio = RadioPlayer(sampleRate)
    @Volatile var radioOn = false
    /** Souffle entre deux stations (frames restantes), écrit par l'UI. */
    @Volatile var radioStatic = 0
    @Volatile var radioLevel = 0.8f
    /** La radio joue vraiment (tampon rempli) : pour l'affichage « connexion… ». */
    @Volatile var radioPlaying = false
        private set
    @Volatile var inputPeak = 0f
    @Volatile var masterPeak = 0f
    @Volatile var masterGain = 1f

    // ---------------------------------------------------------------- transport
    @Volatile var playing = false
    @Volatile var reverse = false
    @Volatile var speed = 1.0                 // varispeed (1 = vitesse nominale)
    @Volatile var inertia = 0.35              // 0 = instantané, 1 = gros moteur lent
    @Volatile var scrubbing = false
    /** Position visée pendant un scrub (jog ou glisser sur la bande) : la bande la suit en douceur, sans sauts. */
    @Volatile var scrubTarget = 0.0
    /** Pitch bend momentané (anneau du jog en lecture) : multiplie la vitesse, 1 = neutre. */
    @Volatile var bend = 1.0
    @Volatile var recordEnabled = false
    @Volatile var resample = false            // enregistre le master au lieu de l'entrée
    @Volatile var monitorInput = false
    @Volatile var latencyFrames = 0
    /** Retard du tampon d'entrée (réserve anti-clics), ajouté à la compensation des prises. */
    @Volatile var inputDelayFrames = 0
        private set
    /** Nombre de fois où l'entrée s'est trouvée à sec (chaque fois, la réserve grandit). */
    @Volatile var inputGlitches = 0
        private set
    /** Plus gros paquet livré par l'entrée (en échantillons), pour le diagnostic. */
    @Volatile var inputBurstFrames = 0
        private set

    @Volatile var loopOn = false
    @Volatile var loopStart = 0L
    @Volatile var loopEnd = 0L
    @Volatile var punchOn = false
    @Volatile var punchIn = 0L
    @Volatile var punchOut = 0L

    @Volatile var metronomeOn = false
    @Volatile var bpm = 120.0
    @Volatile var beatsPerBar = 4

    /** Position publiée pour l'UI (frames). */
    @Volatile var position = 0.0
        private set
    @Volatile var currentRate = 0.0
        private set
    @Volatile private var seekTo = Double.NaN

    fun seek(frames: Double) { seekTo = max(0.0, frames); if (!running) position = seekTo }
    val framesPerBeat: Double get() = sampleRate * 60.0 / bpm

    // ---------------------------------------------------------------- prises en cours
    class Take(val track: Int, val startPos: Double, val rate: Double, val compensation: Int) {
        val chunks = ArrayList<FloatArray>()
        private var cur = FloatArray(CHUNK)
        private var fill = 0
        @Volatile var frames = 0L
        fun add(v: Float) {
            if (fill == CHUNK) { chunks.add(cur); cur = FloatArray(CHUNK); fill = 0 }
            cur[fill++] = v; frames++
        }
        fun finish(): FloatArray {
            val out = FloatArray(frames.toInt())
            var o = 0
            for (c in chunks) { System.arraycopy(c, 0, out, o, c.size); o += c.size }
            System.arraycopy(cur, 0, out, o, fill)
            return out
        }
        companion object { const val CHUNK = 32768 }
    }

    val liveTakes = arrayOfNulls<Take>(Tape.TRACKS)   // lu par l'UI pour dessiner la prise
    private val committer = Executors.newSingleThreadExecutor()

    private fun commitTake(take: Take) {
        committer.execute {
            val raw = take.finish()
            if (raw.size < 64) return@execute
            val r = take.rate
            val absR = abs(r)
            val len = max(1, (raw.size * absR).toInt())
            var data = if (abs(absR - 1.0) < 1e-6) raw else Dsp.resample(raw, len)
            if (r < 0) data = data.reversedArray()
            val head = take.startPos - take.compensation * r
            var start = if (r > 0) head.roundToLong() else (head - len).roundToLong()
            var offset = 0L
            if (start < 0) { offset = -start; start = 0 }
            val length = data.size - offset
            if (length <= 0) return@execute
            val id = addBuffer(data)
            val clip = Clip(newClipId(), take.track, id, start, offset.toDouble(), length)
            edit { TapeOps.place(it, clip, newClipId) }
        }
    }

    // ---------------------------------------------------------------- thread audio
    /** Le moteur est en veille (aucune sortie audio, presque aucun calcul). */
    @Volatile var idle = false
        private set

    /** Rien à faire : ni lecture, ni scrub, ni radio, ni monitoring, ni écoute de bloc, ni prise, ni secousse. */
    private fun wantsIdle(): Boolean =
        !playing && !scrubbing && !recordEnabled && !radioOn && !monitorInput && !auditioning && !pads.busy &&
            abs(currentRate) < 1e-4 && liveTakes.all { it == null } && mojo.shake <= 0.001f && radioStatic <= 0

    @Volatile private var running = false
    private var thread: Thread? = null
    var inputAvailable = false
        private set
    var inputChannels = 0
        private set
    /** Entrée choisie par l'utilisateur (null = aucune en particulier). */
    @Volatile var preferredInput: AudioDeviceInfo? = null
    /** Entrée réellement utilisée, connue une fois l'enregistreur démarré. */
    @Volatile var activeInput: AudioDeviceInfo? = null
        private set
    /** USB exigé : si Android branche quand même le micro, on coupe l'entrée plutôt que d'enregistrer la pièce. */
    @Volatile var requireUsb = false
    @Volatile var inputMuted = false
        private set
    @Volatile var onInputRouted: (() -> Unit)? = null
    /** Retrouve un AudioDeviceInfo à partir de son id (fourni par l'activité). */
    @Volatile var deviceResolver: ((Int) -> AudioDeviceInfo?)? = null
    /** Le flux natif a été perdu (carte débranchée…) : l'activité relance l'audio. */
    @Volatile var onStreamLost: (() -> Unit)? = null
    /** true quand l'audio passe par Oboe / AAudio. */
    @Volatile var nativeIo = false
        private set
    /** Si non null : l'entrée est le son joué par les autres apps (capture de lecture Android 10+). */
    @Volatile var captureProjection: MediaProjection? = null
    val capturingSystem: Boolean get() = captureProjection != null

    fun start(withInput: Boolean) {
        if (running) return
        running = true
        thread = Thread({ audioLoop(withInput) }, "quatre-audio").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
        for (t in 0 until Tape.TRACKS) liveTakes[t]?.let { liveTakes[t] = null; commitTake(it) }
    }

    fun restart(withInput: Boolean) { stop(); start(withInput) }

    private fun buildCaptureRecorder(mp: MediaProjection): AudioRecord? = try {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid())          // pas notre propre sortie : évite la boucle
            .build()
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val rec = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(cfg)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
            )
            .setBufferSizeInBytes(max(min, blockFrames * 4 * 2 * 4))
            .build()
        if (rec.state == AudioRecord.STATE_INITIALIZED) { inputChannels = 2; rec } else { rec.release(); null }
    } catch (e: SecurityException) { null } catch (e: Exception) { null }

    private fun buildRecorder(): AudioRecord? {
        captureProjection?.let { return buildCaptureRecorder(it) }
        val source = if (unprocessedSource) MediaRecorder.AudioSource.UNPROCESSED
                     else MediaRecorder.AudioSource.VOICE_RECOGNITION
        for (mask in intArrayOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)) {
            try {
                val min = AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_FLOAT)
                if (min <= 0) continue
                val rec = AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setChannelMask(mask).build()
                    )
                    // tampon large : les cartes USB livrent par paquets ; un tampon trop court déborde = clics
                    .setBufferSizeInBytes(max(min * 2, (sampleRate / 8) * 2 * 4))
                    .build()
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    preferredInput?.let { rec.setPreferredDevice(it) }
                    inputChannels = if (mask == AudioFormat.CHANNEL_IN_STEREO) 2 else 1
                    return rec
                }
                rec.release()
            } catch (e: SecurityException) {
                return null
            } catch (e: Exception) { /* essaie le format suivant */ }
        }
        return null
    }

    private fun buildTrack(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            )
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(max(min, blockFrames * 4 * 2 * 8))   // capacité large, taille réglée à la volée
            .build()
    }

    private fun audioLoop(withInput: Boolean) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        // Chemin natif (Oboe / AAudio) si possible ; la capture du son des autres apps reste en Java.
        var nativeCh = -1
        val native = captureProjection == null && NativeAudio.available && run {
            nativeCh = try { NativeAudio.open(sampleRate, withInput, preferredInput?.id ?: 0, unprocessedSource) } catch (_: Throwable) { -1 }
            nativeCh >= 0 && (NativeAudio.start() || run { NativeAudio.close(); false })
        }
        nativeIo = native
        val track: AudioTrack? = if (native) null else buildTrack()
        val rec = if (native || !withInput) null else buildRecorder()
        if (native) inputChannels = nativeCh
        val hasInput = if (native) nativeCh > 0 else rec != null
        inputAvailable = hasInput
        val inCh = if (native) 2 else max(1, inputChannels)

        // FIFO d'entrée stéréo (absorbe les irrégularités entre AudioRecord et AudioTrack)
        val fifoCap = sampleRate * 2
        val fifo = FloatArray(fifoCap * 2)
        var fifoRead = 0; var fifoCount = 0
        // Tampon d'entrée élastique : on attend d'avoir une réserve (inTarget) avant de lire, et on lit
        // un tout petit peu plus vite ou plus lentement (±0,3 %, interpolé) pour la garder stable.
        // Avant : lecture dès le 1er échantillon → trous remplis de zéros et excédent jeté = clics (surtout en USB).
        var inTarget = blockFrames * 4
        var inPrimed = false
        var inFrac = 0.0
        var inRatio = 1.0
        var inErr = 0.0
        var lastInL = 0f; var lastInR = 0f
        var maxBurst = 0
        val inRaw = FloatArray(blockFrames * 8 * inCh)
        val out = FloatArray(blockFrames * 2)


        rec?.startRecording()
        activeInput = if (native) (if (hasInput) deviceResolver?.invoke(NativeAudio.info(NativeAudio.IN_DEVICE)) ?: preferredInput else null)
                      else rec?.routedDevice
        inputMuted = requireUsb && activeInput?.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
        onInputRouted?.invoke()
        // latence adaptative : on part bas, et on agrandit le tampon à chaque sous-alimentation
        val burst = if (native) max(32, NativeAudio.info(NativeAudio.BURST)) else blockFrames
        val cap = if (native) 8192 else track!!.bufferCapacityInFrames
        var bufFrames = if (native) blockFrames + burst * 2 else minOf(cap, blockFrames * 3)
        var underruns: Int
        if (native) { NativeAudio.setTarget(bufFrames); underruns = NativeAudio.info(NativeAudio.UNDERRUNS) }
        else { track!!.bufferSizeInFrames = bufFrames; underruns = track.underrunCount }
        if (latencyFrames == 0) latencyFrames = if (native) bufFrames + burst * 2 else bufFrames + blockFrames * 3
        track?.play()

        var pos = position
        var rate = 0.0
        var smoothTarget = pos
        var bendSm = 1.0
        var wasRecording = false
        var clickPhase = 0.0; var clickEnv = 0.0; var clickFreq = 1000.0
        val clickDecay = exp(-1.0 / (0.025 * sampleRate))
        val peaks = FloatArray(Tape.TRACKS)
        val panL = FloatArray(Tape.TRACKS); val panR = FloatArray(Tape.TRACKS)
        val gains = FloatArray(Tape.TRACKS)
        val trackVal = FloatArray(Tape.TRACKS)
        val rfr = FloatArray(2)
        var radioPrimed = false
        var stLp = 0f; var stHp = 0f
        val rnd = java.util.Random()
        val cand = Array(Tape.TRACKS) { ArrayList<Clip>(16) }
        val tilts = Array(Tape.TRACKS) { Tilt(sampleRate) }
        val tiltG = FloatArray(Tape.TRACKS)
        val routeA = BooleanArray(Tape.TRACKS); val routeB = BooleanArray(Tape.TRACKS)
        val prDelta = 0.55 * sampleRate          // une spire de bande
        var prLp = 0f; var prHp = 0f
        val prLpC = (1 - exp(-2 * PI * 2500.0 / sampleRate)).toFloat()
        val prHpC = (1 - exp(-2 * PI * 180.0 / sampleRate)).toFloat()


        var quietBlocks = 0
        while (running) {
            // --- veille : rien ne joue depuis ~1 s → on suspend la sortie et on attend (réveil en ~20 ms)
            if (wantsIdle()) {
                if (quietBlocks * blockFrames > sampleRate) {
                    idle = true
                    if (native) NativeAudio.pause() else { track!!.pause(); track.flush() }
                    while (running && wantsIdle() && seekTo.isNaN()) Thread.sleep(20)
                    idle = false
                    // vide ce qui s'est accumulé à l'entrée pendant la veille
                    if (rec != null) { while (rec.read(inRaw, 0, inRaw.size, AudioRecord.READ_NON_BLOCKING) > 0) {} }
                    fifoRead = 0; fifoCount = 0; inPrimed = false; inFrac = 0.0
                    if (native) { if (!NativeAudio.start()) { onStreamLost?.invoke(); break } } else track!!.play()
                    quietBlocks = 0
                    continue
                }
            } else quietBlocks = 0
            // --- entrée : on lit tout ce qui est dispo, sans bloquer
            if (hasInput) {
                val got = if (native) NativeAudio.read(inRaw, inRaw.size / 2) * 2
                          else rec!!.read(inRaw, 0, inRaw.size, AudioRecord.READ_NON_BLOCKING)
                var i = 0
                while (i + inCh - 1 < got) {
                    val l = if (inputMuted) 0f else inRaw[i]; val r = if (inputMuted) 0f else if (inCh == 2) inRaw[i + 1] else l
                    if (fifoCount == fifoCap) { fifoRead = (fifoRead + 1) % fifoCap; fifoCount-- }
                    val w = (fifoRead + fifoCount) % fifoCap
                    fifo[w * 2] = l; fifo[w * 2 + 1] = r; fifoCount++
                    i += inCh
                }
                // réserve = au moins 1,5 paquet de la carte (les cartes USB livrent souvent 5 à 20 ms d'un coup)
                val burst = got / inCh
                if (burst > maxBurst) {
                    maxBurst = burst; inputBurstFrames = burst
                    inTarget = max(inTarget, minOf(fifoCap / 4, burst * 3 / 2 + blockFrames))
                }
                if (!inPrimed && fifoCount >= inTarget) { inPrimed = true; inFrac = 0.0 }
                // dérive d'horloge : on ajuste doucement la vitesse de lecture pour rester autour de la réserve
                inErr += ((fifoCount - inTarget).toDouble() / inTarget - inErr) * 0.02
                inRatio = 1.0 + (inErr * 0.004).coerceIn(-0.003, 0.003)
                // gros excès (appli en pause, à-coup du système) : on se recale d'un coup, rare
                if (fifoCount > inTarget * 4) { val drop = fifoCount - inTarget; fifoRead = (fifoRead + drop) % fifoCap; fifoCount -= drop }
                inputDelayFrames = inTarget
            }

            val sk = seekTo
            if (!sk.isNaN()) { seekTo = Double.NaN; pos = sk; endTakes(); wasRecording = false }

            // --- paramètres de bloc
            val tp = tape
            // blocs candidats de chaque piste pour ce bloc audio (évite de parcourir toute la bande à chaque échantillon)
            run {
                val margin = (abs(rate) + 16) * blockFrames + sampleRate
                val lo = pos - margin; val hi = pos + margin
                val lOn = loopOn && loopEnd > loopStart
                for (t in 0 until Tape.TRACKS) {
                    val list = cand[t]; list.clear()
                    val all = tp.byTrack[t]
                    for (k in all.indices) {
                        val c = all[k]
                        val cs = c.start - c.xfIn / 2.0; val ce = c.end + c.xfOut / 2.0
                        val near = ce >= lo && cs <= hi
                        val nearLoop = lOn && ((ce >= loopStart - margin && cs <= loopStart + margin) ||
                                               (ce >= loopEnd - margin && cs <= loopEnd + margin))
                        if (near || nearLoop) list.add(c)
                    }
                }
            }
            val anySolo = trackSolo.any { it }
            for (t in 0 until Tape.TRACKS) {
                val p = (trackPan[t] + 1f) * (PI / 4).toFloat()
                panL[t] = cos(p); panR[t] = sin(p)
                gains[t] = if (trackMute[t] || (anySolo && !trackSolo[t])) 0f else trackGain[t]
            }
            for (t in 0 until Tape.TRACKS) tiltG[t] = Tilt.gainFor(trackTilt[t])
            for (t in 0 until Tape.TRACKS) { routeA[t] = trackFx[t] == 1; routeB[t] = trackFx[t] == 2 }
            fxA.update(); fxB.update(); mojo.update()
            val mojoOn = mojo.active
            val prGain = if (mojo.enabled) mojo.print else 0f
            val prPre = prGain * 0.03f; val prPost = prGain * 0.015f   // ≈ -30 / -36 dB à fond
            val fpb = framesPerBeat
            val coef = if (inertia <= 0.001) 1.0 else 1.0 / (1.0 + inertia * sampleRate * 0.35)
            val scrubCoef = 1.0 / (0.003 * sampleRate)
            val scrubTau = 0.022 * sampleRate
            val smoothCoef = 1.0 / (0.012 * sampleRate)
            val bendCoef = 1.0 / (0.02 * sampleRate)
            val mg = masterGain
            var inPk = inputPeak * 0.9f; var mPk = masterPeak * 0.9f
            for (t in 0 until Tape.TRACKS) peaks[t] = trackPeak[t] * 0.9f

            for (i in 0 until blockFrames) {
                val scr = scrubbing
                if (!scr) smoothTarget = pos
                else smoothTarget += (scrubTarget - smoothTarget) * smoothCoef   // lisse les marches des évènements tactiles
                bendSm += (bend - bendSm) * bendCoef
                val target = when {
                    scr -> ((smoothTarget - pos) / scrubTau).coerceIn(-12.0, 12.0)
                    playing -> (if (reverse) -speed else speed) * bendSm
                    else -> 0.0
                }
                val recWanted = recordEnabled && playing && !scr
                rate = when {
                    recWanted -> target
                    scr -> rate + (target - rate) * scrubCoef
                    else -> rate + (target - rate) * coef
                }
                if (abs(rate) < 1e-5 && target == 0.0) rate = 0.0

                // entrée
                var inL = 0f; var inR = 0f
                if (inPrimed && fifoCount >= 2) {
                    val r1 = (fifoRead + 1) % fifoCap
                    val f = inFrac.toFloat()
                    inL = fifo[fifoRead * 2] + (fifo[r1 * 2] - fifo[fifoRead * 2]) * f
                    inR = fifo[fifoRead * 2 + 1] + (fifo[r1 * 2 + 1] - fifo[fifoRead * 2 + 1]) * f
                    inFrac += inRatio
                    while (inFrac >= 1.0 && fifoCount > 1) { inFrac -= 1.0; fifoRead = (fifoRead + 1) % fifoCap; fifoCount-- }
                    lastInL = inL; lastInR = inR
                } else if (hasInput) {
                    // à sec : on agrandit la réserve et on attend qu'elle se remplisse ; fondu au lieu d'un trou sec
                    if (inPrimed) { inPrimed = false; inTarget = minOf(fifoCap / 4, inTarget + blockFrames * 2); inputGlitches++ }
                    lastInL *= 0.995f; lastInR *= 0.995f
                    inL = lastInL; inR = lastInR
                }
                val radioNow = radioOn
                if (radioNow) {
                    // la radio remplace l'entrée ; on attend ~0,4 s de tampon avant de lire (et après une coupure)
                    inL = 0f; inR = 0f
                    val ring = radio.ring
                    ring.consumeFlush()
                    if (!radioPrimed && ring.available > sampleRate / 4) radioPrimed = true
                    if (radioPrimed) {
                        if (ring.read(rfr)) { inL = rfr[0] * radioLevel; inR = rfr[1] * radioLevel } else radioPrimed = false
                    }
                    radioPlaying = radioPrimed
                    // souffle entre deux stations (court, discret ; s'efface dès que la station joue)
                    var st = radioStatic
                    if (st > 0 && radioPrimed && st > 2400) st = 2400
                    if (st > 0) {
                        val n = rnd.nextFloat() - 0.5f
                        stLp += (n - stLp) * 0.35f; stHp += (stLp - stHp) * 0.02f
                        val env = min(1f, st / 2400f) * 0.06f
                        inL += (stLp - stHp) * env; inR += (stLp - stHp) * env
                        radioStatic = st - 1
                    }
                } else { radioPrimed = false; radioPlaying = false }
                inPk = max(inPk, max(abs(inL), abs(inR)))

                // enregistrement : démarre / arrête les prises
                val p = pos
                // le punch utilise la zone de boucle (une seule zone, posée sur la règle)
                val inPunch = !punchOn || loopEnd <= loopStart || (p >= loopStart && p < loopEnd)
                val recNow = recWanted && inPunch && rate != 0.0
                if (recNow && !wasRecording) startTakes(p, rate)
                else if (!recNow && wasRecording) endTakes()
                else if (recNow) {
                    // changement de vitesse pendant la prise → nouvelle prise
                    val any = liveTakes.firstOrNull { it != null }
                    if (any != null && any.rate != rate) { endTakes(); startTakes(p, rate) }
                }
                wasRecording = recNow

                // lecture des pistes
                var l = 0f; var r = 0f
                var aL = 0f; var aR = 0f; var bL = 0f; var bR = 0f
                for (t in 0 until Tape.TRACKS) {
                    val raw = if (liveTakes[t] != null) 0f else readClips(cand[t], p)
                    val v = tilts[t].process(raw, tiltG[t])
                    trackVal[t] = v
                    val g = v * gains[t]
                    peaks[t] = max(peaks[t], abs(v))
                    val gl = g * panL[t]; val gr = g * panR[t]
                    val ra = routeA[t]; val rb = routeB[t]
                    when {
                        ra -> { aL += gl; aR += gr }              // entre dans la chaîne en A (puis B)
                        rb -> { bL += gl; bR += gr }              // entre directement en B
                        else -> { l += gl; r += gr }              // direct
                    }
                }
                // chaîne globale A → B
                fxA.process(aL, aR)
                fxB.process(fxA.outL + bL, fxA.outR + bR)
                l += fxB.outL; r += fxB.outR
                // print-through : pré-écho (spire suivante) et post-écho, lus sur la bande, sombres et lointains
                if (prGain > 0f) {
                    var gh = 0f
                    for (t in 0 until Tape.TRACKS) if (gains[t] > 0f && liveTakes[t] == null) {
                        gh += (readClips(cand[t], p + prDelta) * prPre + readClips(cand[t], p - prDelta) * prPost) * gains[t]
                    }
                    prLp += (gh - prLp) * prLpC; prHp += (prLp - prHp) * prHpC
                    val g = prLp - prHp
                    l += g; r += g
                }
                // pads (samples) puis effets de performance sur tout le mix
                pads.process(if (radioNow) (inL + inR) * 0.5f else (inL + inR) * 0.5f)
                l += pads.outL; r += pads.outR
                pads.processFx(l, r); l = pads.perf.outL; r = pads.perf.outR
                // mojo : la machine à bande sur la sortie (avant Resample, donc imprimé par lui)
                if (mojoOn) { mojo.process(l, r); l = mojo.outL; r = mojo.outR }
                // la radio s'entend toujours quand elle est choisie (propre, hors mojo)
                if (radioNow) { l += inL; r += inR }
                // écoute d'un bloc seul
                val al = auditionList
                if (al != null) {
                    val c = al[0]
                    val v = readClips(al, c.start + auditionPos) * 0.9f
                    l += v; r += v
                    auditionPos += 1.0
                    if (auditionPos >= c.length) { auditionList = null; auditioning = false }
                }

                // monitoring de l'entrée sur les pistes armées
                if (monitorInput && !resample && !radioNow) {
                    for (t in 0 until Tape.TRACKS) if (trackArmed[t]) {
                        val s = inputFor(t, inL, inR) * trackGain[t]
                        l += s * panL[t]; r += s * panR[t]
                    }
                }

                // écriture des prises
                if (recNow) {
                    val masterMono = (l + r) * 0.5f
                    for (t in 0 until Tape.TRACKS) liveTakes[t]?.add(if (resample) masterMono else inputFor(t, inL, inR))
                }

                // métronome (sortie seulement)
                if (metronomeOn && rate > 0) {
                    val b0 = floor(p / fpb); val b1 = floor((p + rate) / fpb)
                    if (b1 != b0) {
                        clickEnv = 0.5
                        clickFreq = if (b1.toLong() % max(1, beatsPerBar) == 0L) 1600.0 else 1000.0
                    }
                }
                if (clickEnv > 1e-4) {
                    clickPhase += 2 * PI * clickFreq / sampleRate
                    val c = (sin(clickPhase) * clickEnv).toFloat()
                    l += c; r += c
                    clickEnv *= clickDecay
                }

                l *= mg; r *= mg
                mPk = max(mPk, max(abs(l), abs(r)))
                out[i * 2] = l.coerceIn(-1f, 1f)
                out[i * 2 + 1] = r.coerceIn(-1f, 1f)

                // avance de la bande
                var np = p + rate
                if (loopOn && loopEnd > loopStart && !scr) {
                    val ls = loopStart.toDouble(); val le = loopEnd.toDouble()
                    if (rate > 0 && p < le && np >= le) { np -= (le - ls); if (wasRecording) { endTakes(); wasRecording = false } }
                    else if (rate < 0 && p >= ls && np < ls) { np += (le - ls); if (wasRecording) { endTakes(); wasRecording = false } }
                }
                if (np < 0) { np = 0.0; if (!scrubbing) rate = 0.0 }
                pos = np
            }

            for (t in 0 until Tape.TRACKS) trackPeak[t] = peaks[t]
            inputPeak = inPk; masterPeak = mPk
            position = pos
            currentRate = rate
            if (native) {
                if (NativeAudio.write(out, blockFrames) < 0) { onStreamLost?.invoke(); break }
            } else track!!.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING)
            // compte les blocs silencieux (queues d'effets éteintes, plus rien en sortie)
            if (mPk < 1e-4f) quietBlocks++ else quietBlocks = 0
            val u = if (native) NativeAudio.info(NativeAudio.UNDERRUNS) else track!!.underrunCount
            if (u != underruns) {
                underruns = u
                if (bufFrames < cap) {
                    bufFrames = minOf(cap, bufFrames + if (native) burst else blockFrames)
                    if (native) NativeAudio.setTarget(bufFrames) else track!!.bufferSizeInFrames = bufFrames
                }
            }
        }

        endTakes()
        activeInput = null
        try { rec?.stop() } catch (_: Exception) {}
        rec?.release()
        track?.stop(); track?.release()
        if (native) NativeAudio.close()
        nativeIo = false
    }

    private fun inputFor(t: Int, l: Float, r: Float): Float = when (trackInput[t]) {
        0 -> l
        1 -> r
        else -> (l + r) * 0.5f
    }

    private fun startTakes(p: Double, rate: Double) {
        val comp = if (resample) 0 else latencyFrames + inputDelayFrames
        for (t in 0 until Tape.TRACKS) if (trackArmed[t]) liveTakes[t] = Take(t, p, rate, comp)
    }

    private fun endTakes() {
        for (t in 0 until Tape.TRACKS) {
            val tk = liveTakes[t] ?: continue
            liveTakes[t] = null
            commitTake(tk)
        }
    }

    /**
     * Échantillon d'une piste à la position p : micro-fondus aux bords, fondus réglés,
     * et crossfades (puissance constante) là où deux blocs collés se chevauchent.
     */
    fun readTrack(tp: Tape, t: Int, p: Double): Float = readClips(tp.byTrack[t], p)

    private fun readClips(clips: List<Clip>, p: Double): Float {
        var out = 0.0
        val maxXf = sampleRate.toDouble()
        for (i in clips.indices) {
            val c = clips[i]
            if (p < c.start - maxXf) break
            val hi = c.xfIn / 2.0; val ho = c.xfOut / 2.0
            if (p < c.start - hi || p >= c.end + ho) continue
            val buf = buffers[c.bufferId] ?: continue
            val local = p - c.start
            val v = if (c.mode == Clip.MODE_GRAIN) readGrains(c, buf, p) else interp(buf, c.bufferPos(local))
            val f = min(FADE.toDouble(), c.length / 2.0)
            var env = 1.0
            // côté gauche
            if (c.xfIn > 0) {
                if (local < hi) env *= sin(PI / 2 * ((local + hi) / c.xfIn).coerceIn(0.0, 1.0))
            } else {
                env *= min(1.0, local / f)
                if (c.fadeIn > 0 && local < c.fadeIn) env *= local / c.fadeIn
            }
            // côté droit
            val rem = c.length - local
            if (c.xfOut > 0) {
                if (rem < ho) env *= cos(PI / 2 * ((ho - rem) / c.xfOut).coerceIn(0.0, 1.0))
            } else {
                env *= min(1.0, rem / f)
                if (c.fadeOut > 0 && rem < c.fadeOut) env *= rem / c.fadeOut
            }
            out += v * env * c.gain
        }
        return out.toFloat()
    }

    private fun interp(buf: FloatArray, bp: Double): Float {
        if (bp < 0) return 0f
        val i0 = bp.toInt()
        if (i0 >= buf.size) return 0f
        val fr = (bp - i0).toFloat()
        val s1 = if (i0 + 1 < buf.size) buf[i0 + 1] else buf[i0]
        return buf[i0] + (s1 - buf[i0]) * fr
    }

    /**
     * Lecture granulaire sans état : deux grains fenêtrés (Hann, 50 % de recouvrement) sur une grille fixe
     * de la bande. Chaque grain démarre là où la tête « devrait » être dans la source (étirement),
     * plus un décalage aléatoire (flux), et se lit à la vitesse du pitch. Déterministe → identique en export.
     */
    private fun readGrains(c: Clip, buf: FloatArray, p: Double): Float {
        val gl = max(256.0, c.grainMs * sampleRate / 1000.0)
        val hop = gl / 2
        val k = floor(p / hop).toLong()
        val srcLen = c.srcLength
        var sum = 0.0
        for (j in 0..1) {
            val kk = k - j
            val tk = kk * hop
            val u = p - tk
            val w = 0.5 - 0.5 * cos(2 * PI * u / gl)
            val jit = if (c.flux > 0) grainNoise(kk, c.bufferId) * c.flux * gl * 2 else 0.0
            val src = (tk - c.start) * c.stretch + jit + u * c.pitchRatio
            if (src < 0 || src >= srcLen) continue
            sum += interp(buf, c.srcToBuffer(src)) * w
        }
        return sum.toFloat()
    }

    private fun grainNoise(k: Long, seed: Int): Double {
        var h = k * 6364136223846793005L + seed * 1442695040888963407L
        h = h xor (h ushr 33); h *= -0xae502812aa7333L; h = h xor (h ushr 29)
        return ((h ushr 11).toDouble() / (1L shl 53).toDouble()) * 2 - 1
    }

    // ---------------------------------------------------------------- rendu hors-ligne
    fun renderTrack(tp: Tape, t: Int, s: Long, e: Long): FloatArray {
        val n = max(0L, e - s).toInt()
        return FloatArray(n) { readTrack(tp, t, (s + it).toDouble()) }
    }

    /** Les effets sont utilisés (pour ajouter leur queue à l'export). */
    val fxInUse: Boolean get() = (fxA.mix > 0f && trackFx.any { it == 1 }) || (fxB.mix > 0f && trackFx.any { it != 0 })

    /** Mix stéréo entrelacé : gain/pan/mute/solo, tilt, départs d'effets (copies neuves des effets). */
    fun renderMix(tp: Tape, s: Long, e: Long): FloatArray {
        val n = max(0L, e - s).toInt()
        val out = FloatArray(n * 2)
        val anySolo = trackSolo.any { it }
        val ga = FloatArray(Tape.TRACKS); val gl = FloatArray(Tape.TRACKS); val gr = FloatArray(Tape.TRACKS)
        val tg = FloatArray(Tape.TRACKS)
        val tilts = Array(Tape.TRACKS) { Tilt(sampleRate) }
        for (t in 0 until Tape.TRACKS) {
            ga[t] = if (trackMute[t] || (anySolo && !trackSolo[t])) 0f else trackGain[t]
            val p = (trackPan[t] + 1f) * (PI / 4).toFloat()
            gl[t] = cos(p); gr[t] = sin(p); tg[t] = Tilt.gainFor(trackTilt[t])
        }
        val a = FxSlot(sampleRate, fxA.type).also { it.p1 = fxA.p1; it.p2 = fxA.p2; it.mix = fxA.mix; it.update() }
        val b = FxSlot(sampleRate, fxB.type).also { it.p1 = fxB.p1; it.p2 = fxB.p2; it.mix = fxB.mix; it.update() }
        val mg = masterGain
        val mj = Mojo(sampleRate).also { it.copySettingsFrom(mojo); it.update() }
        val mjOn = mj.active
        val prG = if (mojo.enabled) mojo.print else 0f
        val prD = 0.55 * sampleRate
        var pLp = 0f; var pHp = 0f
        val pLpC = (1 - exp(-2 * PI * 2500.0 / sampleRate)).toFloat()
        val pHpC = (1 - exp(-2 * PI * 180.0 / sampleRate)).toFloat()
        for (i in 0 until n) {
            var l = 0f; var r = 0f; var aL = 0f; var aR = 0f; var bL = 0f; var bR = 0f
            for (t in 0 until Tape.TRACKS) {
                val v = tilts[t].process(readTrack(tp, t, (s + i).toDouble()), tg[t]) * ga[t]
                val vl = v * gl[t]; val vr = v * gr[t]
                when {
                    trackFx[t] == 1 -> { aL += vl; aR += vr }
                    trackFx[t] == 2 -> { bL += vl; bR += vr }
                    else -> { l += vl; r += vr }
                }
            }
            a.process(aL, aR); b.process(a.outL + bL, a.outR + bR)
            var ol = l + b.outL; var or = r + b.outR
            if (prG > 0f) {
                var gh = 0f
                val pos = (s + i).toDouble()
                for (t in 0 until Tape.TRACKS) if (ga[t] > 0f)
                    gh += (readTrack(tp, t, pos + prD) * prG * 0.03f + readTrack(tp, t, pos - prD) * prG * 0.015f) * ga[t]
                pLp += (gh - pLp) * pLpC; pHp += (pLp - pHp) * pHpC
                ol += pLp - pHp; or += pLp - pHp
            }
            if (mjOn) { mj.process(ol, or); ol = mj.outL; or = mj.outR }
            out[i * 2] = ol * mg
            out[i * 2 + 1] = or * mg
        }
        return out
    }

    /** Ping-pong : somme les pistes sources (gain de piste inclus) dans un nouveau bloc sur la cible. */
    fun bounce(sources: List<Int>, target: Int, s: Long, e: Long) {
        val tp = tape
        val n = max(0L, e - s).toInt()
        if (n == 0 || sources.isEmpty()) return
        val data = FloatArray(n)
        for (t in sources) {
            val g = trackGain[t]
            for (i in 0 until n) data[i] += readTrack(tp, t, (s + i).toDouble()) * g
        }
        val id = addBuffer(data)
        edit { TapeOps.place(it, Clip(newClipId(), target, id, s, 0.0, n.toLong()), newClipId) }
    }

    /** Pose un audio importé sur une piste. */
    fun insertAudio(data: FloatArray, track: Int, at: Long) {
        if (data.isEmpty()) return
        val id = addBuffer(data)
        edit { TapeOps.place(it, Clip(newClipId(), track, id, at, 0.0, data.size.toLong()), newClipId) }
    }

    companion object { const val FADE = 96 }
}
