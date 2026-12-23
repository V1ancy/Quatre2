package app.quatre

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.view.MotionEvent
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import app.quatre.audio.CaptureService
import app.quatre.audio.Clip
import app.quatre.audio.Dsp
import app.quatre.audio.Engine
import app.quatre.audio.ProjectStore
import app.quatre.audio.Tape
import app.quatre.audio.TapeOps
import app.quatre.ui.ArrangerView
import app.quatre.ui.CueColumn
import app.quatre.ui.IconBtn
import app.quatre.ui.Icons
import app.quatre.ui.JogView
import app.quatre.ui.Manual
import app.quatre.ui.MixFxView
import app.quatre.ui.PerformView
import app.quatre.ui.PadWaveView
import app.quatre.audio.Pad
import app.quatre.audio.PerfFx
import app.quatre.audio.Slicer
import app.quatre.audio.NativeAudio
import app.quatre.ui.RadioUi
import app.quatre.ui.MixerView
import app.quatre.ui.RoundToggle
import app.quatre.ui.ReelsView
import app.quatre.ui.SpeedFader
import app.quatre.ui.Ui
import app.quatre.ui.Ui.Btn
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private lateinit var engine: Engine
    private lateinit var store: ProjectStore
    private lateinit var projectName: String

    private lateinit var reels: ReelsView
    private lateinit var reelsR: ReelsView
    private lateinit var counter: app.quatre.ui.CounterView
    private lateinit var arranger: ArrangerView
    private lateinit var jog: JogView
    private lateinit var mixer: MixerView
    private lateinit var mixFx: MixFxView
    private lateinit var perform: PerformView
    private var importForPad = -1
    private lateinit var padEditor: LinearLayout
    private var padWave: PadWaveView? = null
    private var editBtn: Btn? = null
    private var sliceMode = false
    private val sliceMarks = ArrayList<Long>()
    private var sliceMarksPad = -1
    private var autoSens = -1
    private lateinit var panel: FrameLayout
    private var currentTab = 0
    private val liveToggles = ArrayList<View>()
    private lateinit var title: TextView
    private val tabViews = ArrayList<TextView>()
    private var speedFader: SpeedFader? = null
    private var cueColumn: CueColumn? = null
    private var bpmBtn: TextView? = null
    private lateinit var metroBtn: IconBtn
    private lateinit var inputBtn: Btn
    private lateinit var radioUi: RadioUi
    private lateinit var audioManager: AudioManager
    private var micGranted = false

    private lateinit var playBtn: IconBtn
    private lateinit var recBtn: IconBtn
    private lateinit var loopBtn: IconBtn
    private lateinit var punchBtn: IconBtn

    private var clipboard: Clip? = null

    // ------------------------------------------------------------------ cycle de vie
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Ui.init(this)
        volumeControlStream = AudioManager.STREAM_MUSIC

        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        audioManager = am
        val sr = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
        val fpb = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 192
        val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        engine = Engine(sr, max(64, fpb), unprocessed)
        store = ProjectStore(this)

        val prefs = getPreferences(MODE_PRIVATE)
        shakeOn = prefs.getBoolean("shake", false); shakeSens = prefs.getFloat("shakeSens", 0.5f)
        projectName = prefs.getString("project", null)?.takeIf { store.exists(it) } ?: newName()
        if (store.exists(projectName)) store.load(projectName, engine)

        buildUi()
        engine.onTapeChanged = { runOnUiThread { arranger.tapeChanged() } }
        engine.pads.onPadRecorded = { i, data ->
            runOnUiThread {
                if (data.size < engine.sampleRate / 20) { toast("Prise trop courte"); return@runOnUiThread }
                val id = engine.addBuffer(data)
                setPad(i, engine.pads.pads[i].copy(bufferId = id, offset = 0, length = data.size.toLong(), recordArmed = false,
                    name = engine.pads.pads[i].name.ifBlank { "PRISE ${i + 1}" }))
                perform.invalidatePeaks(); refreshPadEditor()
            }
        }

        engine.onInputRouted = { runOnUiThread { refreshInputLabel() } }
        engine.deviceResolver = { id -> am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id } }
        // flux natif perdu (carte débranchée, autre appli en exclusif…) : on relance, une fois, un peu plus tard
        engine.onStreamLost = { window.decorView.postDelayed({ restartAudio() }, 400) }
        am.registerAudioDeviceCallback(deviceCallback, null)

        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        inputMode = prefs.getString("inputMode", MODE_MIC) ?: MODE_MIC
        engine.start(prepareInput())
        if (!micGranted) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)

        if (!prefs.getBoolean("manualShown", false)) {
            prefs.edit().putBoolean("manualShown", true).apply()
            reels.post { Manual.show(this) }
        }
    }

    // ------------------------------------------------------------------ entrée audio
    private val inputTypes = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    )

    private fun inputs(): List<AudioDeviceInfo> =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type in inputTypes }

    /** Entrée voulue : micro ou USB, jamais l'un à la place de l'autre. MODE_OTHER = casque filaire / Bluetooth. */
    private var inputMode = MODE_MIC

    private fun isUsb(d: AudioDeviceInfo) = d.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
        d.type == AudioDeviceInfo.TYPE_USB_HEADSET || d.type == AudioDeviceInfo.TYPE_USB_ACCESSORY

    private fun usbInput(): AudioDeviceInfo? = inputs().firstOrNull { isUsb(it) }

    private fun selectMode(mode: String) {
        inputMode = mode
        // un casque n'est pas mémorisé : il ne sera peut-être plus là au prochain lancement
        if (mode != MODE_OTHER) getPreferences(MODE_PRIVATE).edit().putString("inputMode", mode).apply()
    }

    /** Règle l'appareil d'entrée selon le mode. false = démarrer sans entrée (USB choisi mais absent). */
    private fun prepareInput(): Boolean {
        engine.requireUsb = false
        if (!micGranted || engine.capturingSystem) return micGranted
        if (inputMode == MODE_OTHER && engine.preferredInput == null) inputMode = MODE_MIC   // après une capture
        when (inputMode) {
            MODE_USB -> {
                engine.requireUsb = true
                engine.preferredInput = usbInput()
                return engine.preferredInput != null
            }
            MODE_MIC -> engine.preferredInput = inputs().firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }
        return true
    }

    /** Ce qu'Android voit sur le port USB, même quand il n'en fait pas une entrée audio. */
    private fun usbReport(): String {
        val devs = try { (getSystemService(USB_SERVICE) as? UsbManager)?.deviceList?.values?.toList() } catch (_: Exception) { null }.orEmpty()
        if (devs.isEmpty()) return "USB : Android ne voit aucun appareil (câble de charge seule, ou « USB contrôlé par » à passer sur ce téléphone)"
        return devs.joinToString("\n") { d ->
            var audioIn = false; var audioOut = false; var midi = false
            for (i in 0 until d.interfaceCount) {
                val itf = d.getInterface(i)
                if (itf.interfaceClass != UsbConstants.USB_CLASS_AUDIO) continue
                if (itf.interfaceSubclass == 3) midi = true
                if (itf.interfaceSubclass != 2 || itf.endpointCount == 0) continue
                // une sortie peut avoir un canal de retour « IN » : elle reste une sortie
                val hasOut = (0 until itf.endpointCount).any { itf.getEndpoint(it).direction == UsbConstants.USB_DIR_OUT }
                if (hasOut) audioOut = true else audioIn = true
            }
            val what = when {
                audioIn && usbInput() == null -> "propose une entrée audio, mais Android ne l'a pas activée"
                audioIn -> "entrée audio" + if (audioOut) " et sortie" else ""
                audioOut -> "sortie audio seulement, pas d'entrée"
                midi -> "MIDI seulement, pas d'audio"
                else -> "pas d'audio"
            }
            "USB : ${d.productName?.trim() ?: "appareil sans nom"} — $what"
        }
    }

    private fun describe(d: AudioDeviceInfo): String {
        val kind = when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Micro du téléphone"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "Casque USB"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Casque-micro filaire"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth (qualité téléphone)"
            else -> "Entrée"
        }
        val name = d.productName?.toString()?.trim().orEmpty()
        val isPhone = name.isEmpty() || name == Build.MODEL || d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
        val ch = d.channelCounts.maxOrNull()
        return buildString {
            append(kind)
            if (!isPhone) append(" — ").append(name)
            if (ch != null && ch > 0 && d.type != AudioDeviceInfo.TYPE_BUILTIN_MIC) append(" ($ch can.)")
        }
    }

    private fun shortLabel(d: AudioDeviceInfo?): String = when (d?.type) {
        null -> "🎙 —"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "🎙 Micro"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "🎙 USB"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "🎙 Jack"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "🎙 BT"
        else -> "🎙 Entrée"
    }

    private fun refreshInputLabel() {
        if (!::inputBtn.isInitialized) return
        inputBtn.text = when {
            engine.radioOn -> "📻 Radio"
            !micGranted -> "🎙 off"
            engine.capturingSystem -> "🔊 Tél."
            inputMode == MODE_USB && (engine.preferredInput == null || engine.inputMuted) -> "🎙 USB ✕"
            else -> shortLabel(engine.activeInput ?: engine.preferredInput)
        }
        inputBtn.on = inputMode != MODE_MIC || engine.capturingSystem || engine.radioOn
    }

    private fun restartAudio() {
        val wasRec = engine.recordEnabled
        engine.recordEnabled = false
        engine.restart(prepareInput())
        refreshInputLabel()
        if (wasRec) { recBtn.on = false; toast("Entrée changée : enregistrement interrompu") }
    }

    private fun chooseInput() {
        val usb = if (micGranted) usbInput() else null
        val others = if (micGranted) inputs().filter { !isUsb(it) && it.type != AudioDeviceInfo.TYPE_BUILTIN_MIC } else emptyList()
        val labels = listOf("Micro du téléphone", usb?.let { describe(it) } ?: "USB — aucune entrée trouvée") +
            others.map { describe(it) } + "Son du téléphone (autres apps)" + "Radio web…"
        val captureIdx = labels.size - 2
        val radioIdx = labels.size - 1
        val current = when {
            engine.radioOn -> radioIdx
            engine.capturingSystem -> captureIdx
            inputMode == MODE_USB -> 1
            inputMode == MODE_OTHER -> others.indexOfFirst { it.id == engine.preferredInput?.id }.let { if (it < 0) -1 else it + 2 }
            else -> 0
        }
        // diagnostic de l'entrée active : fréquence, taille des paquets, réserve, trous
        val sr = engine.sampleRate
        val diag = if (engine.inputAvailable && !engine.radioOn)
            (if (engine.nativeIo) "Oboe" + (if (NativeAudio.info(NativeAudio.EXCLUSIVE) == 1) " exclusif" else " partagé") +
                " · ${"%.1f".format(NativeAudio.info(NativeAudio.SAMPLE_RATE) / 1000.0)} kHz · rafale ${NativeAudio.info(NativeAudio.BURST)} · coupures ${NativeAudio.info(NativeAudio.UNDERRUNS)}\n"
             else "Java · ") +
            "${"%.1f".format(sr / 1000.0)} kHz · paquets ${engine.inputBurstFrames * 1000 / sr} ms · réserve ${engine.inputDelayFrames * 1000 / sr} ms · trous ${engine.inputGlitches}"
        else ""
        val title = TextView(this).apply {
            text = listOf("Entrée audio", diag, usbReport()).filter { it.isNotEmpty() }.joinToString("\n")
            setTextColor(Ui.TEXT); textSize = 15f; setPadding(dp(22), dp(18), dp(22), dp(6))
        }
        AlertDialog.Builder(this).setCustomTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), current) { dlg, i ->
                dlg.dismiss()
                if (i == radioIdx) { radioUi.openBrowser(); return@setSingleChoiceItems }
                if (engine.radioOn) radioUi.stop()
                if (!micGranted) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return@setSingleChoiceItems }
                if (i == captureIdx) { startSystemCapture(); return@setSingleChoiceItems }
                stopSystemCapture(restart = false)
                when (i) {
                    0 -> selectMode(MODE_MIC)
                    1 -> selectMode(MODE_USB)
                    else -> { selectMode(MODE_OTHER); engine.preferredInput = others[i - 2] }
                }
                restartAudio()
            }.setNegativeButton("Annuler", null).show()
    }

    // ------------------------------------------------------------------ capture du son des autres apps
    private fun startSystemCapture() {
        if (engine.capturingSystem) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    private fun onCaptureConsent(resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK || data == null) { toast("Capture refusée"); return }
        CaptureService.listener = { mp ->
            runOnUiThread {
                if (mp == null) { toast("Capture impossible sur cet appareil"); return@runOnUiThread }
                engine.preferredInput = null
                engine.captureProjection = mp
                restartAudio()
                refreshInputLabel()
                toast("Lance le son dans l'autre app, puis ● ici. Certaines apps bloquent la capture (silence).")
            }
        }
        CaptureService.onStopped = {
            runOnUiThread {
                if (engine.captureProjection != null) {
                    engine.captureProjection = null
                    restartAudio(); refreshInputLabel()
                    toast("Capture arrêtée : retour à l'entrée précédente")
                }
            }
        }
        startForegroundService(Intent(this, CaptureService::class.java)
            .putExtra(CaptureService.EXTRA_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_DATA, data))
    }

    private fun stopSystemCapture(restart: Boolean) {
        if (engine.captureProjection == null) return
        engine.captureProjection = null
        CaptureService.onStopped = null
        stopService(Intent(this, CaptureService::class.java))
        if (restart) restartAudio()
        refreshInputLabel()
    }

    private var initialDevicesSeen = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            // Android rappelle une première fois avec les appareils déjà présents : on l'ignore
            if (!initialDevicesSeen) { initialDevicesSeen = true; return }
            if (!micGranted || !::recBtn.isInitialized) return
            val usb = added.firstOrNull { it.isSource && isUsb(it) } ?: return
            if (engine.capturingSystem) return
            if (inputMode == MODE_USB) { restartAudio(); toast("Entrée : ${describe(usb)}") }
            else toast("USB branché : touche 🎙 pour le choisir comme entrée")
        }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (!micGranted || !::recBtn.isInitialized || engine.capturingSystem) return
            val pref = engine.preferredInput ?: return
            if (removed.none { it.id == pref.id }) return
            if (inputMode == MODE_OTHER) selectMode(MODE_MIC)
            restartAudio()
            toast(if (inputMode == MODE_USB) "USB débranché : plus d'entrée" else "Entrée débranchée : retour au micro")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1) return
        val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        micGranted = ok
        engine.restart(prepareInput())
        refreshInputLabel()
        if (!ok) toast("Sans le micro, seule la lecture et l'import fonctionnent.")
    }

    override fun onResume() { super.onResume(); Choreographer.getInstance().postFrameCallback(frame); updateShakeSensor() }

    // ------------------------------------------------------------------ secouement (accéléromètre)
    private var shakeOn = false
    private var shakeSens = 0.5f
    private var shakeEnv = 0f
    private var lastSensorNs = 0L
    private val grav = FloatArray(3)
    private var linearSensor = false

    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            var x = e.values[0]; var y = e.values[1]; var z = e.values[2]
            if (!linearSensor) {
                // retire la gravité (passe-bas) si le capteur « linéaire » n'existe pas
                for (i in 0..2) grav[i] += (e.values[i] - grav[i]) * 0.1f
                x -= grav[0]; y -= grav[1]; z -= grav[2]
            }
            val m = kotlin.math.sqrt(x * x + y * y + z * z)
            val dt = if (lastSensorNs == 0L) 0.02f else ((e.timestamp - lastSensorNs) / 1e9f).coerceIn(0.001f, 0.1f)
            lastSensorNs = e.timestamp
            // zone morte large : tenir, marcher ou poser le téléphone ne déclenche rien
            val thr = 4f + (1f - shakeSens) * 10f
            val lvl = ((m - thr) / 12f).coerceIn(0f, 1f)
            shakeEnv = if (lvl > shakeEnv) shakeEnv + (lvl - shakeEnv) * 0.5f else shakeEnv * kotlin.math.exp(-dt / 0.6f)
            engine.mojo.shake = if (shakeEnv < 0.002f) 0f else shakeEnv
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun updateShakeSensor() {
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        sm.unregisterListener(shakeListener)
        engine.mojo.shake = 0f; shakeEnv = 0f; lastSensorNs = 0L
        if (!shakeOn) return
        val lin = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        linearSensor = lin != null
        val sensor = lin ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sm.registerListener(shakeListener, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    /** ⋯ → Mojo : saturation, compression, usure, wow/flutter, secouement. */
    private fun mojoDialog() {
        val m = engine.mojo
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4)) }
        fun label() = TextView(this).apply { setTextColor(Ui.TEXT); textSize = 12f; setPadding(0, dp(10), 0, dp(2)) }
        val onBtn = Btn(this, if (m.enabled) "MOJO : ACTIF" else "MOJO : COUPÉ") { b ->
            m.enabled = !m.enabled; b.on = m.enabled; b.text = if (m.enabled) "MOJO : ACTIF" else "MOJO : COUPÉ"
        }.apply { on = m.enabled }
        box.addView(onBtn, lp(MATCH, WRAP))
        fun slider(name: String, get: () -> Float, set: (Float) -> Unit) {
            val l = label()
            fun upd() { l.text = "$name : ${(get() * 100).roundToInt()} %" }
            upd(); box.addView(l)
            box.addView(SeekBar(this).apply { max = 100; progress = (get() * 100).roundToInt()
                setOnSeekBarChangeListener(simple { set(it / 100f); upd() }) })
        }
        slider("Saturation", { m.sat }, { m.sat = it })
        slider("Compression", { m.comp }, { m.comp = it })
        slider("Usure (la matière devient granuleuse et poussiéreuse)", { m.wear }, { m.wear = it })
        slider("Wow & flutter", { m.wow }, { m.wow = it })
        slider("Print-through (échos fantômes)", { m.print }, { m.print = it })
        val shakeBtn = Btn(this, if (shakeOn) "SECOUER : ACTIF" else "SECOUER : COUPÉ") { b ->
            shakeOn = !shakeOn; b.on = shakeOn; b.text = if (shakeOn) "SECOUER : ACTIF" else "SECOUER : COUPÉ"
            getPreferences(MODE_PRIVATE).edit().putBoolean("shake", shakeOn).apply()
            updateShakeSensor()
        }.apply { on = shakeOn }
        box.addView(shakeBtn, lp(MATCH, WRAP).apply { topMargin = dp(14) })
        slider("Sensibilité au secouement", { shakeSens }, { shakeSens = it; getPreferences(MODE_PRIVATE).edit().putFloat("shakeSens", it).apply() })
        box.addView(TextView(this).apply {
            text = "Secouer franchement le téléphone fait tanguer la bande, puis elle se stabilise. Marche même mojo coupé."
            setTextColor(Ui.DIM); textSize = 11f; setPadding(0, dp(6), 0, 0)
        })
        AlertDialog.Builder(this).setTitle("Mojo").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null).show()
    }

    override fun onPause() {
        super.onPause()
        (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(shakeListener)
        engine.mojo.shake = 0f
        Choreographer.getInstance().removeFrameCallback(frame)
        save()
    }

    override fun onDestroy() {
        engine.radio.stop()
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        stopSystemCapture(restart = false)
        engine.stop(); super.onDestroy()
    }

    private var lastPosDrawn = -1.0
    private var frameCount = 0
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            frameCount++
            jog.tick()
            // on ne redessine que si quelque chose bouge (bande, prise, niveaux, scrub) : économie de batterie
            val pos = engine.position
            val moving = engine.playing || engine.scrubbing || abs(engine.currentRate) > 1e-4 ||
                engine.liveTakes.any { it != null } || pos != lastPosDrawn || engine.auditioning ||
                engine.trackPeak.any { it > 1e-3f } || engine.masterPeak > 1e-3f
            if (moving || frameCount % 15 == 0) {
                lastPosDrawn = pos
                reels.invalidate(); reelsR.invalidate(); counter.invalidate(); arranger.invalidate()
                if (jog.isShown) jog.invalidate()
                if (mixer.isShown) mixer.invalidate()
                if (mixFx.isShown) mixFx.invalidate()
                for (v in liveToggles) if (v.isShown) v.invalidate()
            }
            if (perform.isShown && (engine.pads.busy || frameCount % 15 == 0)) { perform.invalidate(); padWave?.let { if (it.isShown) it.invalidate() } }
            if (playBtn.on != engine.playing) {
                playBtn.on = engine.playing
                playBtn.icon = if (engine.playing) Icons.Id.PAUSE else Icons.Id.PLAY
            }
            radioUi.tick()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun save() {
        val name = projectName
        getPreferences(MODE_PRIVATE).edit().putString("project", name).apply()
        if (engine.tape.clips.isEmpty() && !store.exists(name)) return
        thread { try { store.save(name, engine) } catch (e: Exception) { runOnUiThread { toast("Sauvegarde ratée : ${e.message}") } } }
    }

    private fun newName() = "Bande " + SimpleDateFormat("yyyy-MM-dd HH'h'mm", Locale.FRANCE).format(Date())

    // ------------------------------------------------------------------ interface
    private fun dp(v: Int) = Ui.dpi(this, v)
    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
        }
        val side = dp(6)

        radioUi = RadioUi(this, engine) { refreshInputLabel() }

        // bandeau unique : bobine | projet + source + menu / compteur | tempo | métronome | bobine
        val tapeRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.bg(Ui.PANEL, Ui.dp(this@MainActivity, 6f), dp(1), Ui.TEXT)
            setPadding(dp(4), 0, dp(4), 0)
        }
        reels = ReelsView(this, engine, -1).apply { onReelClick = { mojoDialog() } }
        tapeRow.addView(reels, lp(dp(44), MATCH))
        val center = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        title = TextView(this).apply {
            text = "$projectName ▾"; setTextColor(Ui.TEXT); textSize = 9f
            typeface = Ui.MONO_BOLD; isAllCaps = true; letterSpacing = 0.04f
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { openProjects() }
        }
        top.addView(title, lp(0, WRAP, 1f))
        inputBtn = Btn(this, "🎙") { chooseInput() }.apply { textSize = 8f; setPadding(dp(5), dp(1), dp(5), dp(1)) }
        top.addView(inputBtn, lp(WRAP, dp(20)).apply { marginStart = dp(4) })
        top.addView(IconBtn(this, Icons.Id.MENU) { showMenu(it) }.apply { iconSize = Ui.dp(this@MainActivity, 13f) }, lp(dp(26), dp(20)).apply { marginStart = dp(4) })
        center.addView(top, lp(MATCH, WRAP))
        counter = app.quatre.ui.CounterView(this, engine).apply { onClick = { gotoDialog() } }
        center.addView(counter, lp(MATCH, dp(24)).apply { topMargin = dp(3) })
        tapeRow.addView(center, lp(0, MATCH, 1f))
        bpmBtn = TextView(this).apply {
            gravity = Gravity.CENTER; setTextColor(Ui.AMBER); typeface = Ui.MONO_BOLD; textSize = 13f
            background = Ui.bg(Ui.PANEL, Ui.dp(this@MainActivity, 4f), dp(1), Ui.TEXT)
            setLineSpacing(0f, 0.85f)
            // appuis répétés = tap tempo ; appui long = saisir la valeur
            setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); tapTempo(); flashBpm() }
            setOnLongClickListener { tempoDialog(); true }
        }
        tapeRow.addView(bpmBtn, lp(dp(44), dp(40)))
        metroBtn = IconBtn(this, Icons.Id.METRO) { engine.metronomeOn = !engine.metronomeOn; it.on = engine.metronomeOn }
            .apply { on = engine.metronomeOn; iconSize = Ui.dp(this@MainActivity, 15f) }
        tapeRow.addView(metroBtn, lp(dp(28), dp(40)).apply { marginStart = dp(4) })
        reelsR = ReelsView(this, engine, 1).apply { onReelClick = { mojoDialog() } }
        tapeRow.addView(reelsR, lp(dp(44), MATCH))
        root.addView(tapeRow, lp(MATCH, dp(56)).apply { marginStart = side; marginEnd = side; topMargin = dp(4) })
        root.addView(radioUi.buildBar(), lp(MATCH, WRAP).apply { marginStart = side; marginEnd = side; topMargin = dp(4) })
        refreshTempo()

        // arrangeur
        arranger = ArrangerView(this, engine).apply {
            onSelectionChanged = { refreshEditBar() }
            background = Ui.bg(Ui.PANEL2, Ui.dp(this@MainActivity, 6f), dp(1), Ui.TEXT)
            clipToOutline = true
        }
        root.addView(arranger, lp(MATCH, 0, 1f).apply { marginStart = side; marginEnd = side; topMargin = dp(4) })

        // barre des blocs contextuelle : une seule rangée
        val toolHolder = FrameLayout(this)
        val idleRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        idleRow.addView(IconBtn(this, Icons.Id.DROP, "DROP") { drop() }.apply { iconSize = Ui.dp(this@MainActivity, 14f) }, lp(0, MATCH, 1f).apply { marginEnd = dp(4) })
        idleRow.addView(TextView(this).apply {
            text = "touche un bloc pour l'éditer"; setTextColor(Ui.DIM); textSize = 9f; gravity = Gravity.CENTER
        }, lp(0, MATCH, 3f).apply { marginEnd = dp(4) })
        idleRow.addView(IconBtn(this, Icons.Id.UNDO, "↶ / ↷") { engine.undo() }.apply {
            iconSize = Ui.dp(this@MainActivity, 14f)
            setOnLongClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); engine.redo(); true }
        }, lp(0, MATCH, 1f))
        val selRow = LinearLayout(this)
        fun tool(ic: Icons.Id, lbl: String, color: Int = Ui.AMBER, on: Boolean = false, f: () -> Unit) =
            selRow.addView(IconBtn(this, ic, lbl, color) { f() }.apply { iconSize = Ui.dp(this@MainActivity, 14f); this.on = on },
                lp(0, MATCH, 1f).apply { marginEnd = dp(4) })
        tool(Icons.Id.CUT, "COUPER") { cut() }
        tool(Icons.Id.LIFT, "LIFT") { lift() }
        tool(Icons.Id.DUP, "DUPL.") { duplicate() }
        tool(Icons.Id.DEL, "SUPPR.") { deleteClip() }
        tool(Icons.Id.SPEED, "RÉGLER", on = true) { clipSettings() }
        toolHolder.addView(idleRow, FrameLayout.LayoutParams(MATCH, MATCH))
        toolHolder.addView(selRow, FrameLayout.LayoutParams(MATCH, MATCH))
        idleBar = idleRow; selBar = selRow
        root.addView(toolHolder, lp(MATCH, dp(38)).apply { marginStart = side; marginEnd = side; topMargin = dp(4) })
        refreshEditBar()

        // onglets DECK / MIX
        val tabRow = LinearLayout(this).apply { background = Ui.bg(Ui.PANEL, Ui.dp(this@MainActivity, 4f), dp(1), Ui.TEXT) }
        panel = FrameLayout(this)
        val deck = buildDeck()
        val mixPage = buildMixPage()
        val perfPage = buildPerformPage()
        val pages = listOf<View>(deck, mixPage, perfPage)
        pages.forEach { panel.addView(it, FrameLayout.LayoutParams(MATCH, MATCH)) }
        listOf("DECK", "MIX", "PERFORM").forEachIndexed { i, name ->
            val t = TextView(this).apply {
                text = name; gravity = Gravity.CENTER; textSize = 10f; typeface = Ui.MONO_BOLD; letterSpacing = 0.06f
                setOnClickListener {
                    tabViews.forEachIndexed { k, v ->
                        v.setBackgroundColor(if (k == i) Ui.TEXT else 0); v.setTextColor(if (k == i) Ui.PANEL else Ui.TEXT)
                    }
                    pages.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
                    currentTab = i; updatePanelHeight()
                }
            }
            tabViews.add(t)
            tabRow.addView(t, lp(0, MATCH, 1f))
        }
        tabViews[0].performClick()
        root.addView(tabRow, lp(MATCH, dp(26)).apply { marginStart = side; marginEnd = side; topMargin = dp(4) })
        root.addView(panel, lp(MATCH, dp(210)).apply { marginStart = side; marginEnd = side; topMargin = dp(4) })

        // transport : toujours visible
        val transport = LinearLayout(this).apply {
            setBackgroundColor(Ui.PANEL)
            setPadding(side, dp(6), side, dp(6))
        }
        fun tb(icon: Icons.Id, color: Int = Ui.AMBER, f: (IconBtn) -> Unit): IconBtn {
            val b = IconBtn(this, icon, null, color, f).apply { iconSize = Ui.dp(this@MainActivity, 20f) }
            transport.addView(b, lp(0, MATCH, 1f).apply { marginEnd = dp(6) })
            return b
        }
        // bouton étroit : retour au début (ou au début de la zone de boucle)
        transport.addView(IconBtn(this, Icons.Id.TO_START) { engine.seek(if (engine.loopOn) engine.loopStart.toDouble() else 0.0) }
            .apply { iconSize = Ui.dp(this@MainActivity, 16f) }, lp(dp(44), MATCH).apply { marginEnd = dp(6) })
        tb(Icons.Id.STOP) {
            if (engine.playing || engine.recordEnabled) { engine.playing = false; engine.recordEnabled = false; recBtn.on = false }
            else engine.seek(if (engine.loopOn) engine.loopStart.toDouble() else 0.0)
        }
        playBtn = tb(Icons.Id.PLAY) { engine.playing = !engine.playing }
        recBtn = tb(Icons.Id.REC, Ui.RED) {
            if (!engine.inputAvailable && !engine.resample && !engine.radioOn) { toast(if (micGranted && inputMode == MODE_USB) "Aucune entrée USB : touche 🎙 pour voir pourquoi" else "Micro indisponible (permission ?)"); return@tb }
            if (engine.trackArmed.none { a -> a }) { toast("Arme au moins une piste (onglet MIX)"); return@tb }
            engine.recordEnabled = !engine.recordEnabled; it.on = engine.recordEnabled
        }
        root.addView(View(this).apply { setBackgroundColor(Ui.TEXT) }, lp(MATCH, dp(1)).apply { topMargin = dp(4) })
        root.addView(transport, lp(MATCH, dp(56)))

        setContentView(root)
    }

    /** Onglet DECK : tirette de vitesse (ou cues), grand jog, bascules de bande à droite. */
    private fun buildDeck(): View {
        val deck = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

        // colonne gauche : sélecteur tirette / cues + la commande choisie
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val modeRow = LinearLayout(this)
        val holder = FrameLayout(this)
        speedFader = SpeedFader(this) { c -> engine.speed = 2.0.pow(c / 1200.0); cueColumn?.cents = c }.apply { cents = cents() }
        cueColumn = CueColumn(this) { c -> engine.speed = 2.0.pow(c / 1200.0); speedFader?.cents = c }.apply { cents = cents() }
        holder.addView(speedFader, FrameLayout.LayoutParams(MATCH, MATCH))
        holder.addView(cueColumn, FrameLayout.LayoutParams(MATCH, MATCH))
        var cuesOn = false
        lateinit var modeBtn: IconBtn
        fun showCues(on: Boolean) {
            cuesOn = on
            cueColumn?.visibility = if (on) View.VISIBLE else View.GONE
            speedFader?.visibility = if (on) View.GONE else View.VISIBLE
            // l'icône montre le mode actif ; allumé = cues
            modeBtn.icon = if (on) Icons.Id.KEYS else Icons.Id.FADER
            modeBtn.on = on
        }
        modeBtn = IconBtn(this, Icons.Id.FADER, null, Ui.TEXT) { showCues(!cuesOn) }.apply { iconSize = Ui.dp(this@MainActivity, 13f) }
        modeRow.addView(modeBtn, lp(0, MATCH, 1f))
        showCues(false)
        left.addView(modeRow, lp(MATCH, dp(22)).apply { bottomMargin = dp(4) })
        left.addView(holder, lp(MATCH, 0, 1f))
        deck.addView(left, lp(dp(46), MATCH).apply { marginEnd = dp(8) })

        // centre : le jog, aussi grand que possible, avec M / S de la piste active dans les coins
        val jogBox = FrameLayout(this)
        jog = JogView(this, engine)
        jogBox.addView(jog, FrameLayout.LayoutParams(MATCH, MATCH))
        val trackCol = { Ui.TRACK[arranger.currentTrack] }
        val mBtn = RoundToggle(this, "M", { engine.trackMute[arranger.currentTrack] }, trackCol) {
            val t = arranger.currentTrack; engine.trackMute[t] = !engine.trackMute[t]; mixer.invalidate()
        }
        val sBtn = RoundToggle(this, "S", { engine.trackSolo[arranger.currentTrack] }, trackCol) {
            val t = arranger.currentTrack; engine.trackSolo[t] = !engine.trackSolo[t]; mixer.invalidate()
        }
        val revToggle = RoundToggle(this, "◀", { engine.reverse }, { Ui.AMBER }) { engine.reverse = !engine.reverse }
        jogBox.addView(revToggle, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.TOP or Gravity.START))
        liveToggles.add(revToggle)
        jogBox.addView(mBtn, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.BOTTOM or Gravity.START))
        jogBox.addView(sBtn, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.BOTTOM or Gravity.END))
        liveToggles.add(mBtn); liveToggles.add(sBtn)
        deck.addView(jogBox, lp(0, MATCH, 1f))

        // droite : cinq petits carrés
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        fun sq(icon: Icons.Id, label: String, color: Int = Ui.AMBER, f: (IconBtn) -> Unit) =
            IconBtn(this, icon, label, color, f).apply { iconSize = Ui.dp(this@MainActivity, 14f) }.also {
                right.addView(it, lp(dp(44), 0, 1f).apply { bottomMargin = dp(4) })
            }
        loopBtn = sq(Icons.Id.LOOP, "BOUCLE") { toggleLoop() }.apply { on = engine.loopOn }
        punchBtn = sq(Icons.Id.PUNCH, "PUNCH", Ui.RED) { togglePunch() }.apply { on = engine.punchOn }
        sq(Icons.Id.MAGNET, "SNAP", Ui.TEXT) { arranger.snap = !arranger.snap; it.on = arranger.snap }.on = arranger.snap
        sq(Icons.Id.PHONES, "MONIT.") { engine.monitorInput = !engine.monitorInput; it.on = engine.monitorInput }
        sq(Icons.Id.RESAMPLE, "RESAMP.", Ui.RED) {
            engine.resample = !engine.resample; it.on = engine.resample
            if (engine.resample) toast("● enregistre maintenant le master dans les pistes armées")
        }
        deck.addView(right, lp(dp(44), MATCH).apply { marginStart = dp(8) })
        return deck
    }

    /** Onglet MIX : sélecteur VOL / FX + la page choisie. */
    private fun buildMixPage(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val seg = LinearLayout(this).apply { background = Ui.bg(Ui.PANEL, Ui.dp(this@MainActivity, 4f), dp(1), Ui.TEXT) }
        val holder = FrameLayout(this)
        mixer = MixerView(this, engine).apply { onChanged = { arranger.invalidate() } }
        mixFx = MixFxView(this, engine)
        holder.addView(mixer, FrameLayout.LayoutParams(MATCH, MATCH))
        holder.addView(mixFx, FrameLayout.LayoutParams(MATCH, MATCH))
        val segs = ArrayList<TextView>()
        listOf("VOL", "FX").forEachIndexed { i, name ->
            val t = TextView(this).apply {
                text = name; gravity = Gravity.CENTER; textSize = 9f; typeface = Ui.MONO_BOLD
                setOnClickListener {
                    segs.forEachIndexed { k, v -> v.setBackgroundColor(if (k == i) Ui.TEXT else 0); v.setTextColor(if (k == i) Ui.PANEL else Ui.TEXT) }
                    mixer.visibility = if (i == 0) View.VISIBLE else View.GONE
                    mixFx.visibility = if (i == 1) View.VISIBLE else View.GONE
                }
            }
            segs.add(t); seg.addView(t, lp(0, MATCH, 1f))
        }
        segs[0].performClick()
        col.addView(seg, lp(dp(120), dp(20)).apply { bottomMargin = dp(4) })
        col.addView(holder, lp(MATCH, 0, 1f))
        return col
    }

    /** Toucher le compteur : aller à une mesure (et un temps). */
    private fun gotoDialog() {
        val bpb = max(1, engine.beatsPerBar)
        val beat = (engine.position / engine.framesPerBeat).toLong()
        val input = EditText(this).apply {
            setText("${beat / bpb + 1}.${beat % bpb + 1}")
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSelectAllOnFocus(true)
        }
        AlertDialog.Builder(this).setTitle("Aller à (mesure.temps)").setView(input)
            .setPositiveButton("OK") { _, _ ->
                val parts = input.text.toString().replace(',', '.').split('.')
                val bar = parts.getOrNull(0)?.toIntOrNull() ?: return@setPositiveButton
                val bt = (parts.getOrNull(1)?.toIntOrNull() ?: 1).coerceIn(1, bpb)
                engine.seek(((max(1, bar) - 1L) * bpb + (bt - 1)) * engine.framesPerBeat)
            }.setNegativeButton("Annuler", null).show()
        input.requestFocus()
    }

    /** Réglages rarement touchés (ex-onglet BANDE). */
    private fun settingsDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4)) }
        fun label(t: String) = TextView(this).apply { text = t; setTextColor(Ui.TEXT); textSize = 12f; setPadding(0, dp(12), 0, dp(2)) }
        val inertiaL = label("")
        fun inertiaTxt() { inertiaL.text = "Inertie du moteur : ${(engine.inertia * 100).roundToInt()} %" }
        inertiaTxt()
        box.addView(inertiaL)
        box.addView(SeekBar(this).apply { max = 100; progress = (engine.inertia * 100).toInt()
            setOnSeekBarChangeListener(simple { engine.inertia = it / 100.0; inertiaTxt() }) })
        val volL = label("")
        fun volTxt() { volL.text = "Volume général : ${(engine.masterGain * 100).roundToInt()} %" }
        volTxt()
        box.addView(volL)
        box.addView(SeekBar(this).apply { max = 150; progress = (engine.masterGain * 100).roundToInt()
            setOnSeekBarChangeListener(simpleSnap(100, 4) { engine.masterGain = it / 100f; volTxt() }) })
        box.addView(label("Mesure (temps par mesure)"))
        val meterRow = LinearLayout(this)
        val meterBtns = ArrayList<Btn>()
        for (n in 2..7) {
            val b = Btn(this, "$n") { engine.beatsPerBar = n; meterBtns.forEach { it.on = it.text == "$n" }; refreshTempo() }
            b.on = engine.beatsPerBar == n
            meterBtns.add(b)
            meterRow.addView(b, lp(0, WRAP, 1f).apply { marginEnd = dp(3) })
        }
        box.addView(meterRow)
        box.addView(Btn(this, "Compensation de latence…") { latencyDialog() }, lp(MATCH, WRAP).apply { topMargin = dp(14) })
        AlertDialog.Builder(this).setTitle("Réglages").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null).show()
    }

    private fun simple(f: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) f(p) }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
    }

    /** Comme simple(), avec un cran magnétique autour de `center`. */
    private fun simpleSnap(center: Int, tol: Int, f: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
            if (!fromUser) return
            if (p != center && kotlin.math.abs(p - center) <= tol) {
                s.progress = center
                s.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                f(center)
            } else f(p)
        }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
    }

    private fun cents() = (1200 * ln(engine.speed) / ln(2.0)).roundToInt()
    private fun setCents(c: Int) {
        val cc = c.coerceIn(-SpeedFader.RANGE, SpeedFader.RANGE)
        engine.speed = 2.0.pow(cc / 1200.0)
        speedFader?.cents = cc
        cueColumn?.cents = cc
    }

    private val taps = ArrayList<Long>()

    private fun bpmText(b: Double) = if (Math.abs(b - Math.round(b)) < 0.05) "${Math.round(b)}" else String.format(Locale.FRANCE, "%.1f", b)

    private fun refreshTempo() { bpmBtn?.text = "${bpmText(engine.bpm)}\nBPM" }

    private fun setBpm(b: Double) {
        engine.bpm = (Math.round(b.coerceIn(30.0, 300.0) * 10) / 10.0)
        refreshTempo()
    }

    /** Tap tempo : moyenne des derniers intervalles, remise à zéro après 2 s sans tap. */
    private fun tapTempo() {
        val now = android.os.SystemClock.uptimeMillis()
        if (taps.isNotEmpty() && now - taps.last() > 2000) taps.clear()
        taps.add(now)
        if (taps.size > 8) taps.removeAt(0)
        if (taps.size >= 2) setBpm(60000.0 * (taps.size - 1) / (taps.last() - taps.first()))
    }

    /** Petit flash orange du bouton tempo à chaque tap. */
    private fun flashBpm() {
        val b = bpmBtn ?: return
        b.background = Ui.bg(Ui.AMBER, Ui.dp(this, 4f), dp(1), Ui.TEXT); b.setTextColor(Ui.ON_ACCENT)
        b.postDelayed({ b.background = Ui.bg(Ui.PANEL, Ui.dp(this, 4f), dp(1), Ui.TEXT); b.setTextColor(Ui.AMBER) }, 90)
    }

    private fun tempoDialog() {
        val input = EditText(this).apply {
            setText(bpmText(engine.bpm))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSelectAllOnFocus(true)
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(6), dp(20), 0) }
        box.addView(input)
        box.addView(TextView(this).apply { text = "Astuce : tape plusieurs fois sur le tempo pour le régler en rythme."; setTextColor(Ui.DIM); textSize = 11f; setPadding(0, dp(6), 0, 0) })
        AlertDialog.Builder(this).setTitle("Tempo (BPM)").setView(box)
            .setPositiveButton("OK") { _, _ ->
                input.text.toString().replace(',', '.').toDoubleOrNull()?.let { setBpm(it) }
            }.setNegativeButton("Annuler", null).show()
        input.requestFocus()
    }

    private fun head() = engine.position.toLong()

    /** Pas de zone définie : une mesure à partir de la mesure courante. */
    private fun ensureLoopZone() {
        if (engine.loopEnd > engine.loopStart) return
        val bar = engine.framesPerBeat * engine.beatsPerBar
        val st = (engine.position / bar).toLong() * bar
        engine.loopStart = st.toLong(); engine.loopEnd = (st + bar).toLong()
        arranger.invalidate()
    }

    private fun toggleLoop() {
        ensureLoopZone()
        engine.loopOn = !engine.loopOn; loopBtn.on = engine.loopOn
    }

    private fun togglePunch() {
        if (!engine.punchOn && engine.loopEnd <= engine.loopStart) {
            toast("Dessine d'abord la zone en glissant sur la règle de l'arrangeur"); return
        }
        engine.punchOn = !engine.punchOn; punchBtn.on = engine.punchOn
    }

    // ------------------------------------------------------------------ édition des blocs
    private fun selected(): Clip? = engine.tape.find(arranger.selectedId)

    private var idleBar: View? = null
    private var selBar: View? = null

    private fun refreshEditBar() {
        val has = selected() != null
        idleBar?.visibility = if (has) View.GONE else View.VISIBLE
        selBar?.visibility = if (has) View.VISIBLE else View.GONE
    }

    /** RÉGLER : inverser, et accès au gain, à la vitesse et aux fondus du bloc. */
    private fun clipSettings() {
        val c = selected() ?: return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(4)) }
        lateinit var dlg: AlertDialog
        fun row(icon: Icons.Id, label: String, on: Boolean = false, f: () -> Unit) {
            box.addView(IconBtn(this, icon, label) { dlg.dismiss(); f() }.apply { iconSize = Ui.dp(this@MainActivity, 16f); this.on = on },
                lp(MATCH, dp(44)).apply { bottomMargin = dp(6) })
        }
        row(Icons.Id.REV, if (c.reversed) "INVERSÉ (TOUCHER POUR REMETTRE)" else "INVERSER", c.reversed) { reverseClip() }
        row(Icons.Id.GAIN, "GAIN") { clipGain() }
        row(Icons.Id.SPEED, "VITESSE / PITCH / GRANULAIRE") { clipSpeed() }
        row(Icons.Id.FADE, "FONDUS / CROSSFADES") { clipFades() }
        dlg = AlertDialog.Builder(this).setTitle("Régler le bloc").setView(box).setNegativeButton("Fermer", null).create()
        dlg.show()
    }

    private fun cut() {
        val at = head()
        val c = selected()
        if (c != null) engine.edit { TapeOps.split(it, c.id, at, engine.newClipId) }
        else engine.edit { t -> TapeOps.splitAll(t, at, engine.newClipId) }
    }

    private fun lift() {
        val c = selected() ?: return
        clipboard = c
        engine.edit { TapeOps.remove(it, c.id) }
        toast("Bloc en mémoire — « Drop » le pose à la tête, sur la piste active")
    }

    private fun drop() {
        val c = clipboard ?: run { toast("Rien en mémoire (fais un Lift)"); return }
        val placed = c.copy(id = engine.newClipId(), track = arranger.currentTrack, start = head())
        engine.edit { TapeOps.place(it, placed, engine.newClipId) }
        arranger.select(placed.id)
    }

    private fun duplicate() {
        val c = selected() ?: return
        val d = c.copy(id = engine.newClipId(), start = c.end)
        engine.edit { TapeOps.place(it, d, engine.newClipId) }
        arranger.select(d.id)
    }

    private fun reverseClip() {
        val c = selected() ?: return
        engine.edit { TapeOps.replace(it, c.copy(reversed = !c.reversed)) }
    }

    private fun deleteClip() {
        val c = selected() ?: return
        engine.edit { TapeOps.remove(it, c.id) }
    }

    /**
     * Fondus du bloc. Pour chaque côté : s'il y a un bloc collé, la glissière règle un crossfade avec lui,
     * sinon un fondu simple.
     */
    private fun clipFades() {
        val orig = selected() ?: return
        val before = engine.tape
        val prev0 = before.prevOf(orig); val next0 = before.nextOf(orig)
        var cur = orig; var prev = prev0; var next = next0
        val sr = engine.sampleRate
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4)) }
        fun label() = TextView(this).apply { setTextColor(Ui.TEXT); textSize = 12f; setPadding(0, dp(12), 0, dp(2)) }
        val inL = label(); val outL = label()
        fun ms(f: Long) = f * 1000 / sr
        fun txt() {
            inL.text = if (prev != null) "Crossfade avec le bloc précédent : ${ms(cur.xfIn)} ms" else "Fondu d'entrée : ${ms(cur.fadeIn)} ms"
            outL.text = if (next != null) "Crossfade avec le bloc suivant : ${ms(cur.xfOut)} ms" else "Fondu de sortie : ${ms(cur.fadeOut)} ms"
        }
        fun apply() {
            engine.edit(undoable = false) {
                var t = TapeOps.replace(before, cur)
                prev?.let { t = TapeOps.replace(t, it) }
                next?.let { t = TapeOps.replace(t, it) }
                t
            }
            txt()
        }
        // échelle quadratique : précis sur les durées courtes
        fun toFrames(p: Int, maxF: Long) = ((p / 1000.0).let { it * it } * maxF).toLong()
        fun toP(f: Long, maxF: Long) = if (maxF <= 0) 0 else (Math.sqrt(f.toDouble() / maxF) * 1000).roundToInt()
        val maxIn = if (prev != null) minOf(orig.length, prev0!!.length, sr.toLong()) else orig.length
        val maxOut = if (next != null) minOf(orig.length, next0!!.length, sr.toLong()) else orig.length
        box.addView(inL)
        box.addView(SeekBar(this).apply { max = 1000
            progress = toP(if (prev != null) orig.xfIn else orig.fadeIn, maxIn)
            setOnSeekBarChangeListener(simple { p ->
                val f = toFrames(p, maxIn)
                if (prev != null) { cur = cur.copy(xfIn = f); prev = prev!!.copy(xfOut = f) }
                else cur = cur.copy(fadeIn = f.coerceAtMost(cur.length - cur.fadeOut))
                apply() }) })
        box.addView(outL)
        box.addView(SeekBar(this).apply { max = 1000
            progress = toP(if (next != null) orig.xfOut else orig.fadeOut, maxOut)
            setOnSeekBarChangeListener(simple { p ->
                val f = toFrames(p, maxOut)
                if (next != null) { cur = cur.copy(xfOut = f); next = next!!.copy(xfIn = f) }
                else cur = cur.copy(fadeOut = f.coerceAtMost(cur.length - cur.fadeIn))
                apply() }) })
        txt()
        AlertDialog.Builder(this).setTitle("Fondus du bloc").setView(box)
            .setPositiveButton("OK") { _, _ -> if (engine.tape !== before) engine.pushUndo(before) }
            .setNegativeButton("Annuler") { _, _ -> engine.edit(undoable = false) { before } }
            .setOnCancelListener { engine.edit(undoable = false) { before } }
            .show()
    }

    private fun clipGain() {
        val c = selected() ?: return
        val lbl = TextView(this).apply { setTextColor(Ui.TEXT); setPadding(dp(20), dp(12), dp(20), 0) }
        var g = c.gain
        fun upd() { lbl.text = "Gain du bloc : ${(g * 100).roundToInt()} %" }
        upd()
        val bar = SeekBar(this).apply {
            max = 200; progress = (c.gain * 100).roundToInt()
            setOnSeekBarChangeListener(simpleSnap(100, 4) { g = it / 100f; upd() })
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(lbl); addView(bar); setPadding(0, 0, 0, dp(8)) }
        AlertDialog.Builder(this).setView(box)
            .setPositiveButton("OK") { _, _ -> engine.edit { TapeOps.replace(it, c.copy(gain = g)) } }
            .setNegativeButton("Annuler", null).show()
    }

    /** Vitesse / pitch / granulaire du bloc, avec écoute en direct. */
    private fun clipSpeed() {
        val orig = selected() ?: return
        val before = engine.tape
        var cur = orig

        fun cents(x: Double) = (1200 * ln(x) / ln(2.0)).roundToInt()
        fun apply(c: Clip) { cur = c; engine.edit(undoable = false) { TapeOps.place(before, c, engine.newClipId) } }
        fun withStretch(c: Clip, k: Double): Clip {
            val kk = k.coerceIn(1.0 / 8, 8.0)
            val len = (c.srcLength / kk).toLong().coerceAtLeast(64L)
            return c.copy(stretch = c.srcLength / len, length = len)
        }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(4)) }
        fun label() = TextView(this).apply { setTextColor(Ui.TEXT); textSize = 13f; setPadding(0, dp(10), 0, dp(2)) }
        fun bar(maxV: Int, value: Int, f: (Int) -> Unit) = SeekBar(this).apply {
            max = maxV; progress = value
            setOnSeekBarChangeListener(simple(f))
        }

        val modeRow = LinearLayout(this)
        val tapeBtn = Btn(this, "Bande") { }
        val grainBtn = Btn(this, "Granulaire") { }
        modeRow.addView(tapeBtn, lp(0, WRAP, 1f).apply { marginEnd = dp(4) })
        modeRow.addView(grainBtn, lp(0, WRAP, 1f))
        box.addView(modeRow)
        val hint = TextView(this).apply { setTextColor(Ui.DIM); textSize = 12f; setPadding(0, dp(6), 0, 0) }
        box.addView(hint)

        // vitesse (mode bande) ou durée (mode granulaire) : même glissière, ±3 octaves
        val speedLbl = label()
        val speedBar = bar(7200, cents(cur.stretch) + 3600) { v -> apply(withStretch(cur, 2.0.pow((v - 3600) / 1200.0))) }
        box.addView(speedLbl); box.addView(speedBar)

        val pitchLbl = label()
        val pitchBar = bar(4800, (cur.pitch * 100).roundToInt() + 2400) { v -> apply(cur.copy(pitch = (v - 2400) / 100.0)) }
        val grainLbl = label()
        val grainBar = bar(490, (cur.grainMs - 10).roundToInt()) { v -> apply(cur.copy(grainMs = 10.0 + v)) }
        val fluxLbl = label()
        val fluxBar = bar(100, (cur.flux * 100).roundToInt()) { v -> apply(cur.copy(flux = v / 100.0)) }
        val grainViews = listOf<View>(pitchLbl, pitchBar, grainLbl, grainBar, fluxLbl, fluxBar)
        grainViews.forEach { box.addView(it) }

        val quick = LinearLayout(this).apply { setPadding(0, dp(10), 0, 0) }
        quick.addView(Btn(this, "−1 st") {
            if (cur.mode == Clip.MODE_GRAIN) { apply(cur.copy(pitch = Math.floor(cur.pitch - 0.001) )); pitchBar.progress = (cur.pitch * 100).roundToInt() + 2400 }
            else { apply(withStretch(cur, 2.0.pow((Math.floorDiv(cents(cur.stretch) - 1, 100) * 100) / 1200.0))); speedBar.progress = cents(cur.stretch) + 3600 }
        }, lp(0, WRAP, 1f).apply { marginEnd = dp(4) })
        quick.addView(Btn(this, "+1 st") {
            if (cur.mode == Clip.MODE_GRAIN) { apply(cur.copy(pitch = Math.floor(cur.pitch + 0.001) + 1)); pitchBar.progress = (cur.pitch * 100).roundToInt() + 2400 }
            else { apply(withStretch(cur, 2.0.pow((Math.floorDiv(cents(cur.stretch), 100) * 100 + 100) / 1200.0))); speedBar.progress = cents(cur.stretch) + 3600 }
        }, lp(0, WRAP, 1f).apply { marginEnd = dp(4) })
        quick.addView(Btn(this, "Caler mesures") {
            val beat = engine.framesPerBeat; val barF = beat * engine.beatsPerBar
            val unit = if (cur.length < barF * 0.75) beat else barF
            val n = max(1L, Math.round(cur.length / unit))
            apply(cur.withLength((n * unit).toLong()))
            speedBar.progress = cents(cur.stretch) + 3600
        }, lp(0, WRAP, 1.4f).apply { marginEnd = dp(4) })
        quick.addView(Btn(this, "Reset") {
            apply(withStretch(cur, 1.0).copy(pitch = 0.0, flux = 0.0, grainMs = 80.0))
            speedBar.progress = 3600; pitchBar.progress = 2400; grainBar.progress = 70; fluxBar.progress = 0
        }, lp(0, WRAP, 1f))
        box.addView(quick)

        fun refresh() {
            val g = cur.mode == Clip.MODE_GRAIN
            tapeBtn.on = !g; grainBtn.on = g
            grainViews.forEach { it.visibility = if (g) View.VISIBLE else View.GONE }
            hint.text = if (g) "Durée et hauteur indépendantes. Grands grains + flux = texture." else "La hauteur suit la vitesse, comme un sample accéléré / ralenti."
            speedLbl.text = if (g) String.format(Locale.FRANCE, "Durée : %d %%  (%.2f s)", Math.round(100 / cur.stretch), cur.length / engine.sampleRate.toDouble())
                            else String.format(Locale.FRANCE, "Vitesse : ×%.3f  (%+.2f demi-tons)", cur.stretch, cents(cur.stretch) / 100.0)
            pitchLbl.text = String.format(Locale.FRANCE, "Pitch : %+.2f demi-tons", cur.pitch)
            grainLbl.text = String.format(Locale.FRANCE, "Taille des grains : %d ms", cur.grainMs.roundToInt())
            fluxLbl.text = "Flux (aléatoire) : ${(cur.flux * 100).roundToInt()} %"
        }
        // rafraîchit les libellés après chaque changement
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { refresh() }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        }
        for (b in listOf(speedBar, pitchBar, grainBar, fluxBar)) {
            val prev = b
            prev.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p0: Int, fromUser: Boolean) {
                    var p = p0
                    val center = when (s) { speedBar -> 3600; pitchBar -> 2400; else -> -1 }
                    if (fromUser && center >= 0 && p != center && kotlin.math.abs(p - center) <= 40) {
                        p = center; s.progress = center
                        s.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                    if (fromUser) when (s) {
                        speedBar -> apply(withStretch(cur, 2.0.pow((p - 3600) / 1200.0)))
                        pitchBar -> apply(cur.copy(pitch = (p - 2400) / 100.0))
                        grainBar -> apply(cur.copy(grainMs = 10.0 + p))
                        fluxBar -> apply(cur.copy(flux = p / 100.0))
                    }
                    listener.onProgressChanged(s, p, fromUser)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        tapeBtn.setOnClickListener {
            if (cur.mode != Clip.MODE_TAPE) apply(cur.copy(mode = Clip.MODE_TAPE))
            refresh()
        }
        grainBtn.setOnClickListener {
            if (cur.mode != Clip.MODE_GRAIN) apply(cur.copy(mode = Clip.MODE_GRAIN))
            pitchBar.progress = (cur.pitch * 100).roundToInt() + 2400
            refresh()
        }
        refresh()

        AlertDialog.Builder(this).setTitle("Vitesse du bloc")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK") { _, _ -> if (engine.tape !== before) engine.pushUndo(before); arranger.select(cur.id) }
            .setNegativeButton("Annuler") { _, _ -> engine.edit(undoable = false) { before } }
            .setOnCancelListener { engine.edit(undoable = false) { before } }
            .show()
    }

    // ------------------------------------------------------------------ PERFORM : configuration d'un pad
    private fun setPad(i: Int, p: Pad) {
        val arr = engine.pads.pads.copyOf(); arr[i] = p; engine.pads.pads = arr
        perform.invalidate()
    }

    private fun updatePanelHeight() {
        val h = if (currentTab == 2 && perform.editMode) dp(460) else dp(210)
        val l = panel.layoutParams ?: return
        if (l.height != h) { l.height = h; panel.layoutParams = l }
    }

    private fun buildPerformPage(): View {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        perform = PerformView(this, engine).apply {
            onSelect = { engine.pads.stopPreview(); refreshPadEditor() }
            onEditRequest = { i -> selectedPadForEdit(i) }
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(this).apply { text = "12 PADS"; setTextColor(Ui.DIM); textSize = 9f; typeface = Ui.MONO_BOLD }, lp(0, WRAP, 1f))
        head.addView(Btn(this, "■ STOP") { engine.pads.stopAll() }.apply { textSize = 9f; setPadding(dp(8), dp(3), dp(8), dp(3)) },
            lp(WRAP, WRAP).apply { marginEnd = dp(4) })
        editBtn = Btn(this, "ÉDITER") { setEditMode(!perform.editMode) }.apply { textSize = 9f; setPadding(dp(10), dp(3), dp(10), dp(3)) }
        head.addView(editBtn)
        page.addView(head, lp(MATCH, WRAP).apply { bottomMargin = dp(2) })
        page.addView(perform, lp(MATCH, 0, 1f))
        padEditor = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        page.addView(padEditor, lp(MATCH, WRAP).apply { topMargin = dp(6) })
        return page
    }

    /** Bascule jeu / édition. Entrer en édition coupe ce qui joue : on règle au calme. */
    private fun setEditMode(on: Boolean) {
        perform.editMode = on; editBtn?.on = on
        engine.pads.stopAll()
        if (!on) sliceMode = false
        padEditor.visibility = if (on) View.VISIBLE else View.GONE
        if (on) refreshPadEditor() else padWave = null
        updatePanelHeight()
    }

    private fun selectedPadForEdit(i: Int) {
        perform.selectedPad = i
        if (!perform.editMode) setEditMode(true) else refreshPadEditor()
    }

    private fun segRow(items: List<String>, sel: Int, f: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply { background = Ui.bg(Ui.PANEL, Ui.dp(this@MainActivity, 4f), dp(1), Ui.TEXT) }
        val views = ArrayList<TextView>()
        fun paint(t: TextView, on: Boolean) { t.setBackgroundColor(if (on) Ui.TEXT else 0); t.setTextColor(if (on) Ui.PANEL else Ui.TEXT) }
        items.forEachIndexed { k, it ->
            val t = TextView(this).apply { text = it; gravity = Gravity.CENTER; textSize = 9f; typeface = Ui.MONO_BOLD; setPadding(0, dp(6), 0, dp(6)) }
            paint(t, k == sel)
            t.setOnClickListener { views.forEachIndexed { q, v -> paint(v, q == k) }; f(k) }
            views.add(t); row.addView(t, lp(0, WRAP, 1f))
        }
        return row
    }

    /** Réglages du pad sélectionné, sous la grille (mode ÉDITER). */
    private fun refreshPadEditor() {
        if (!::padEditor.isInitialized) return
        padEditor.removeAllViews(); padWave = null
        if (!perform.editMode) return
        val i = perform.selectedPad
        val pad = engine.pads.pads[i]
        fun cur() = engine.pads.pads[i]
        fun upd(f: (Pad) -> Pad) = setPad(i, f(cur()))

        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = when (pad.type) {
            Pad.EMPTY -> "PAD ${i + 1} · VIDE"
            Pad.EFFECT -> "PAD ${i + 1} · EFFET"
            else -> "PAD ${i + 1} · ${pad.name.ifBlank { "SAMPLE" }.uppercase()}"
        }
        head.addView(TextView(this).apply { text = title; setTextColor(Ui.TEXT); textSize = 10f; typeface = Ui.MONO_BOLD }, lp(0, WRAP, 1f))
        if (pad.type != Pad.EMPTY) head.addView(Btn(this, "⋯") { b -> padMenu(i, b) }.apply { textSize = 11f; setPadding(dp(12), dp(2), dp(12), dp(2)) })
        padEditor.addView(head, lp(MATCH, WRAP).apply { bottomMargin = dp(4) })

        fun btnRow(vararg items: Pair<String, () -> Unit>): LinearLayout {
            val row = LinearLayout(this)
            for ((t, f) in items) row.addView(Btn(this, t) { f() }.apply { textSize = 9f; setPadding(dp(2), dp(9), dp(2), dp(9)) }, lp(0, WRAP, 1f).apply { marginEnd = dp(3) })
            return row
        }

        when (pad.type) {
            Pad.EMPTY -> {
                padEditor.addView(TextView(this).apply { text = "Choisis ce que fait ce pad :"; setTextColor(Ui.DIM); textSize = 10f; setPadding(0, 0, 0, dp(6)) })
                padEditor.addView(btnRow("BLOC SÉLECT." to { loadSelectedBlock(i) }, "FICHIER" to { importPadFile(i) }))
                padEditor.addView(btnRow("ENREGISTRER" to { armPadRecord(i) }, "EFFET" to { upd { it.copy(type = Pad.EFFECT) }; refreshPadEditor() }),
                    lp(MATCH, WRAP).apply { topMargin = dp(3) })
            }
            Pad.SAMPLE -> {
                if (pad.recordArmed || pad.length <= 0) {
                    padEditor.addView(TextView(this).apply {
                        text = if (pad.recordArmed) "Tiens le pad ${i + 1} pour enregistrer l'entrée (micro, radio…). Lâche pour finir." else "Pas encore de son : choisis une source dans ⋯."
                        setTextColor(Ui.TEXT); textSize = 11f; setPadding(0, dp(10), 0, dp(10))
                    })
                    return
                }
                if (sliceMarksPad != i) { sliceMarks.clear(); sliceMarksPad = i; autoSens = -1 }
                padEditor.addView(segRow(listOf("DÉBUT / FIN", "TRANCHES → PADS"), if (sliceMode) 1 else 0) { k ->
                    sliceMode = k == 1; engine.pads.stopPreview(); refreshPadEditor()
                }, lp(MATCH, WRAP).apply { bottomMargin = dp(4) })
                val wave = PadWaveView(this, engine).apply {
                    padIndex = i; marks = sliceMarks; sliceMode = this@MainActivity.sliceMode
                    onChange = { off, len -> upd { it.copy(offset = off, length = len) } }
                }
                padWave = wave
                padEditor.addView(wave, lp(MATCH, dp(124)))
                if (sliceMode) { buildSliceTools(i, wave); return }
                padEditor.addView(segRow(listOf("1× JUSQU'AU BOUT", "TANT QUE TENU", "↻ BOUCLE"), pad.mode) { k -> upd { it.copy(mode = k) } },
                    lp(MATCH, WRAP).apply { topMargin = dp(6) })
                val reps = listOf(0, 4, 8, 16, 32)
                val repRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                repRow.addView(TextView(this).apply { text = "RÉPÉTER"; setTextColor(Ui.DIM); textSize = 9f; typeface = Ui.MONO_BOLD }, lp(dp(58), WRAP))
                repRow.addView(segRow(listOf("OFF", "1/4", "1/8", "1/16", "1/32"), reps.indexOf(pad.repeat).coerceAtLeast(0)) { k -> upd { it.copy(repeat = reps[k]) } }, lp(0, WRAP, 1f))
                padEditor.addView(repRow, lp(MATCH, WRAP).apply { topMargin = dp(4) })
                val last = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                last.addView(holdToListen { val c = cur(); engine.pads.preview(c.bufferId, c.offset, c.length, c.reversed, c.pitch) },
                    lp(WRAP, WRAP).apply { marginEnd = dp(4) })
                last.addView(Btn(this, "◀ REV") { b -> upd { it.copy(reversed = !it.reversed) }; b.on = cur().reversed; wave.invalidate() }
                    .apply { textSize = 9f; setPadding(dp(8), dp(6), dp(8), dp(6)); on = pad.reversed })
                val pl = TextView(this).apply { setTextColor(Ui.TEXT); textSize = 9f; typeface = Ui.MONO_BOLD; gravity = Gravity.CENTER }
                fun pt() { val v = cur().pitch; pl.text = "PITCH ${if (v > 0) "+" else ""}$v" }
                pt()
                last.addView(pl, lp(dp(70), WRAP))
                last.addView(SeekBar(this).apply { max = 24; progress = pad.pitch + 12
                    setOnSeekBarChangeListener(simpleSnap(12, 0) { v -> upd { it.copy(pitch = v - 12) }; pt() }) }, lp(0, WRAP, 1f))
                padEditor.addView(last, lp(MATCH, WRAP).apply { topMargin = dp(4) })
            }
            Pad.EFFECT -> {
                for (rowI in 0 until 2) {
                    val row = LinearLayout(this)
                    for (k in rowI * 5 until rowI * 5 + 5) {
                        row.addView(Btn(this, PerfFx.NAMES[k]) { upd { it.copy(fx = k) }; refreshPadEditor() }
                            .apply { textSize = 8f; setPadding(0, dp(9), 0, dp(9)); on = pad.fx == k }, lp(0, WRAP, 1f).apply { marginEnd = dp(3) })
                    }
                    padEditor.addView(row, lp(MATCH, WRAP).apply { bottomMargin = dp(3) })
                }
                padEditor.addView(TextView(this).apply {
                    text = PerfFx.NAMES[pad.fx] + " — " + PerfFx.HINTS[pad.fx] + ". La position du doigt sur le pad dose l'effet."
                    setTextColor(Ui.DIM); textSize = 10f; setPadding(0, dp(4), 0, 0)
                })
                if (pad.fx == PerfFx.FILTER) {
                    padEditor.addView(TextView(this).apply { text = "RÉSONANCE DE BASE"; setTextColor(Ui.DIM); textSize = 9f; typeface = Ui.MONO_BOLD; setPadding(0, dp(8), 0, 0) })
                    padEditor.addView(SeekBar(this).apply { max = 100; progress = (pad.res * 100).toInt()
                        setOnSeekBarChangeListener(simple { v -> upd { it.copy(res = v / 100f) } }) })
                }
            }
        }
    }

    /** Bouton ▶ à tenir : écoute tant que le doigt est posé (voix d'écoute, ne lance aucun pad). */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun holdToListen(start: () -> Unit): View =
        Btn(this, "▶ ÉCOUTER") { }.apply {
            textSize = 9f; setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { on = true; v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); start() }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { on = false; engine.pads.stopPreview() }
                }
                true
            }
        }

    /** Outils du mode TRANCHES : marques auto / égales, puis répartition sur les pads. */
    private fun buildSliceTools(i: Int, wave: PadWaveView) {
        val pad = engine.pads.pads[i]
        val info = TextView(this).apply { setTextColor(Ui.TEXT); textSize = 10f; typeface = Ui.MONO_BOLD }
        lateinit var go: Btn
        fun refreshInfo() {
            val n = wave.bounds().size - 1
            val room = Pad.COUNT - i
            val used = minOf(n, room)
            info.text = if (n <= 1) "1 tranche · tap sur l'onde pour couper" else "$n tranches" + (if (n > room) " · $room tiennent" else "")
            go.text = if (used <= 1) "→ PADS" else "→ PADS ${i + 1}…${i + used}"
            go.alpha = if (n > 1) 1f else 0.4f
        }
        wave.onMarksChanged = { refreshInfo() }
        fun setMarks(m: List<Long>) { sliceMarks.clear(); sliceMarks.addAll(m); wave.invalidate(); refreshInfo() }
        val tools = LinearLayout(this)
        fun tool(t: String, f: (Btn) -> Unit) = Btn(this, t) { b -> f(b) }.apply { textSize = 9f; setPadding(dp(2), dp(9), dp(2), dp(9)) }
            .also { tools.addView(it, lp(0, WRAP, 1f).apply { marginEnd = dp(3) }) }
        val sensNames = arrayOf("AUTO −", "AUTO =", "AUTO +")
        tool(if (autoSens >= 0) sensNames[autoSens] else "AUTO") { b ->
            // chaque appui : plus sensible (−, =, +, puis retour à −)
            autoSens = (autoSens + 1) % 3
            val c = engine.pads.pads[i]; val buf = engine.buffers[c.bufferId] ?: return@tool
            setMarks(Slicer.onsets(buf, c.offset, c.offset + c.length, engine.sampleRate, autoSens))
            b.text = sensNames[autoSens]
            if (sliceMarks.isEmpty()) toast("Pas d'attaque nette : appuie encore sur AUTO, ou pose les marques à la main")
        }
        for (n in intArrayOf(4, 8, 16)) tool("÷ $n") { val c = engine.pads.pads[i]; setMarks(Slicer.equal(c.offset, c.offset + c.length, n)) }
        tool("✕") { setMarks(emptyList()) }
        padEditor.addView(tools, lp(MATCH, WRAP).apply { topMargin = dp(6) })

        val bottom = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bottom.addView(info, lp(0, WRAP, 1f))
        go = Btn(this, "→ PADS") { slicesToPads(i, wave.bounds()) }.apply { textSize = 10f; setPadding(dp(14), dp(9), dp(14), dp(9)); on = true }
        bottom.addView(go)
        padEditor.addView(bottom, lp(MATCH, WRAP).apply { topMargin = dp(6) })
        padEditor.addView(TextView(this).apply {
            text = "tap = couper (et écouter) · glisser une marque = la déplacer · la tirer hors du cadre = l'effacer · numéros = écouter"
            setTextColor(Ui.DIM); textSize = 9f; setPadding(0, dp(6), 0, 0)
        })
        refreshInfo()
    }

    /** Répartit les tranches sur le pad i et les suivants (mêmes réglages que le pad d'origine), puis repasse en jeu. */
    private fun slicesToPads(i: Int, bs: List<Long>) {
        val n = bs.size - 1
        if (n <= 1) { toast("Coupe d'abord : tap sur l'onde, AUTO ou ÷"); return }
        val src = engine.pads.pads[i]
        val used = minOf(n, Pad.COUNT - i)
        val base = src.name.ifBlank { "PAD ${i + 1}" }.take(8)
        fun doIt() {
            for (k in 0 until used) {
                setPad(i + k, src.copy(name = "$base·${k + 1}", offset = bs[k], length = bs[k + 1] - bs[k], recordArmed = false))
            }
            sliceMarks.clear(); sliceMode = false
            perform.invalidatePeaks()
            setEditMode(false)
            toast(if (used < n) "$used tranches sur les pads ${i + 1}…${i + used} (${n - used} ne tenaient pas)" else "$used tranches sur les pads ${i + 1}…${i + used}")
        }
        val taken = (i + 1 until i + used).filter { engine.pads.pads[it].type != Pad.EMPTY }
        if (taken.isEmpty()) doIt()
        else AlertDialog.Builder(this).setMessage("Remplacer ${if (taken.size == 1) "le pad ${taken[0] + 1}" else "les pads " + taken.joinToString(", ") { "${it + 1}" }} ?")
            .setPositiveButton("Remplacer") { _, _ -> doIt() }.setNegativeButton("Annuler", null).show()
    }

    private fun padMenu(i: Int, anchor: View) {
        val pad = engine.pads.pads[i]
        val m = PopupMenu(this, anchor)
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += "Charger le bloc sélectionné" to { loadSelectedBlock(i) }
        items += "Charger un fichier…" to { importPadFile(i) }
        items += "Enregistrer une prise" to { armPadRecord(i) }
        if (pad.type == Pad.SAMPLE && pad.length > 0) items += "Découper ce pad en tranches…" to { sliceMode = true; refreshPadEditor() }
        for (n in intArrayOf(2, 4, 8)) items += "Découper le bloc en $n (pads ${i + 1}…${minOf(Pad.COUNT, i + n)})" to { chopToPads(i, n) }
        items += (if (pad.type == Pad.EFFECT) "Passer en sample" else "Passer en effet") to {
            setPad(i, pad.copy(type = if (pad.type == Pad.EFFECT) Pad.SAMPLE else Pad.EFFECT, recordArmed = false)); refreshPadEditor()
        }
        if (pad.type == Pad.SAMPLE) items += "Renommer…" to { renamePad(i) }
        items += "Vider le pad" to { setPad(i, Pad()); refreshPadEditor() }
        items.forEachIndexed { k, it -> m.menu.add(0, k, k, it.first) }
        m.setOnMenuItemClickListener { items[it.itemId].second(); true }
        m.show()
    }

    private fun loadSelectedBlock(i: Int) {
        val c = selected() ?: run { toast("Sélectionne d'abord un bloc dans la timeline"); return }
        setPad(i, engine.pads.pads[i].copy(type = Pad.SAMPLE, bufferId = c.bufferId, offset = c.offset.toLong(), length = c.srcLength.toLong(),
            reversed = c.reversed, recordArmed = false, name = "PISTE ${c.track + 1}"))
        perform.invalidatePeaks(); refreshPadEditor()
    }

    private fun chopToPads(i: Int, n: Int) {
        val c = selected() ?: run { toast("Sélectionne d'abord un bloc dans la timeline"); return }
        val total = c.srcLength.toLong(); val part = total / n
        for (k in 0 until n) {
            val idx = i + k; if (idx >= Pad.COUNT) break
            val off = if (c.reversed) c.offset.toLong() + total - (k + 1) * part else c.offset.toLong() + k * part
            setPad(idx, Pad(type = Pad.SAMPLE, name = "P${c.track + 1}-${k + 1}", bufferId = c.bufferId, offset = off, length = part, reversed = c.reversed))
        }
        perform.invalidatePeaks(); refreshPadEditor()
    }

    private fun importPadFile(i: Int) {
        importForPad = i
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*" }, 43)
    }

    private fun armPadRecord(i: Int) {
        setPad(i, engine.pads.pads[i].copy(type = Pad.SAMPLE, recordArmed = true))
        refreshPadEditor()
    }

    private fun renamePad(i: Int) {
        val inp = EditText(this).apply { setText(engine.pads.pads[i].name); isSingleLine = true }
        AlertDialog.Builder(this).setTitle("Nom du pad ${i + 1}").setView(inp)
            .setPositiveButton("OK") { _, _ -> setPad(i, engine.pads.pads[i].copy(name = inp.text.toString().trim().take(12))); refreshPadEditor() }
            .setNegativeButton("Annuler", null).show()
    }

    // ------------------------------------------------------------------ menu & projets
    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        val items = listOf(
            "Nouveau projet", "Ouvrir…", "Renommer…", "Exporter WAV (mix + pistes)",
            "Importer un fichier audio…", "Bounce (ping-pong)…", "Compensation de latence…", "Effacer la piste active",
        )
        items.forEachIndexed { i, s -> m.menu.add(0, i, if (i == 10) 0 else i + 1, s) }   // Mojo en tête
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                0 -> newProject()
                1 -> openProjects()
                2 -> renameProject()
                3 -> exportAll()
                4 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"
                }, 42)
                5 -> bounceDialog()
                6 -> settingsDialog()
                7 -> clearTrack()
                8 -> chooseInput()
                9 -> Manual.show(this)
                10 -> mojoDialog()
            }
            true
        }
        m.show()
    }

    private fun stopTransport() {
        engine.playing = false; engine.recordEnabled = false; recBtn.on = false
    }

    private fun newProject() {
        stopTransport()
        if (engine.tape.clips.isNotEmpty() || engine.pads.pads.any { it.type != Pad.EMPTY }) store.save(projectName, engine)
        projectName = newName()
        engine.resetAll()
        title.text = "$projectName ▾"
        perform.invalidatePeaks(); refreshPadEditor()
    }

    private fun openProjects() {
        val names = store.list()
        if (names.isEmpty()) { toast("Aucun projet sauvegardé pour l'instant"); return }
        AlertDialog.Builder(this).setTitle("Projets")
            .setItems(names.toTypedArray()) { _, i ->
                stopTransport()
                if (engine.tape.clips.isNotEmpty() || engine.pads.pads.any { it.type != Pad.EMPTY }) store.save(projectName, engine)
                projectName = names[i]
                store.load(projectName, engine)
                title.text = "$projectName ▾"
                loopBtn.on = engine.loopOn; punchBtn.on = engine.punchOn; metroBtn.on = engine.metronomeOn
                setCents(cents()); refreshTempo()
                arranger.tapeChanged()
                perform.invalidatePeaks(); refreshPadEditor()
            }.show()
    }

    private fun renameProject() {
        val input = EditText(this).apply { setText(projectName); inputType = InputType.TYPE_CLASS_TEXT; setSelectAllOnFocus(true) }
        AlertDialog.Builder(this).setTitle("Nom du projet").setView(input)
            .setPositiveButton("OK") { _, _ ->
                val n = input.text.toString().trim().replace("/", "-")
                if (n.isEmpty() || n == projectName) return@setPositiveButton
                if (store.exists(n)) { toast("Ce nom existe déjà"); return@setPositiveButton }
                if (store.exists(projectName)) store.rename(projectName, n)
                projectName = n; title.text = "$n ▾"; save()
            }.setNegativeButton("Annuler", null).show()
    }

    private fun exportAll() {
        val tape = engine.tape
        if (tape.clips.isEmpty()) { toast("La bande est vide"); return }
        val s = 0L; val e = tape.length
        val base = projectName.replace(Regex("[^\\p{L}\\p{N} _-]"), "_")
        toast("Export en cours…")
        thread {
            val tail = if (engine.fxInUse) engine.sampleRate * 4L else 0L
            var ok = store.exportWav("${base}_mix.wav", engine.renderMix(tape, s, e + tail), 2, engine.sampleRate)
            for (t in 0 until Tape.TRACKS) {
                if (tape.byTrack[t].isEmpty()) continue
                ok = ok and store.exportWav("${base}_piste${t + 1}.wav", engine.renderTrack(tape, t, s, e), 1, engine.sampleRate)
            }
            runOnUiThread { toast(if (ok) "Exporté dans Téléchargements/Quatre (WAV 32 bits float)" else "Export raté") }
        }
    }

    @Deprecated("API Activity classique")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CAPTURE) { onCaptureConsent(resultCode, data); return }
        if (requestCode == 43) {
            val u = data?.data ?: return
            if (resultCode != RESULT_OK) return
            val i = importForPad
            toast("Chargement du pad ${i + 1}…")
            thread {
                try {
                    val pcm = Dsp.decodeToMono(this, u, engine.sampleRate)
                    val name = (u.lastPathSegment ?: "son").substringAfterLast('/').substringBeforeLast('.')
                    runOnUiThread {
                        val id = engine.addBuffer(pcm)
                        setPad(i, engine.pads.pads[i].copy(type = Pad.SAMPLE, bufferId = id, offset = 0, length = pcm.size.toLong(), name = name.take(12), recordArmed = false))
                        perform.invalidatePeaks(); refreshPadEditor()
                    }
                } catch (e: Throwable) { runOnUiThread { toast("Import impossible : ${e.message ?: e.javaClass.simpleName}") } }
            }
            return
        }
        val uri: Uri = data?.data ?: return
        if (requestCode != 42 || resultCode != RESULT_OK) return
        val preferred = arranger.currentTrack
        val at = head()
        toast("Import en cours…")
        thread {
            try {
                val pcm = Dsp.decodeToMono(this, uri, engine.sampleRate)
                // piste active si la place est libre, sinon la première piste libre ; sinon la piste active (↶ possible)
                val end = at + pcm.size
                fun free(t: Int) = engine.tape.byTrack[t].none { it.end > at && it.start < end }
                val track = if (free(preferred)) preferred else (0 until Tape.TRACKS).firstOrNull { free(it) } ?: preferred
                val overwrote = !free(track)
                engine.insertAudio(pcm, track, at)
                runOnUiThread {
                    arranger.setTrack(track)
                    toast("Importé sur la piste ${track + 1} (${"%.1f".format(pcm.size / engine.sampleRate.toDouble())} s)" +
                        if (overwrote) " — a écrasé ce qui s'y trouvait (↶ pour annuler)" else "")
                }
            } catch (e: OutOfMemoryError) {
                runOnUiThread { toast("Fichier trop long pour la mémoire disponible") }
            } catch (e: Throwable) {
                runOnUiThread { toast("Import impossible : ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun bounceDialog() {
        val labels = Array(Tape.TRACKS) { "Piste ${it + 1}" }
        val checked = BooleanArray(Tape.TRACKS) { it != arranger.currentTrack && engine.tape.byTrack[it].isNotEmpty() }
        AlertDialog.Builder(this).setTitle("Pistes à fusionner")
            .setMultiChoiceItems(labels, checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Suivant") { _, _ ->
                val src = (0 until Tape.TRACKS).filter { checked[it] }
                if (src.isEmpty()) return@setPositiveButton
                AlertDialog.Builder(this).setTitle("Vers quelle piste ?")
                    .setItems(labels) { _, target ->
                        val tape = engine.tape
                        val (s, e) = if (engine.loopOn && engine.loopEnd > engine.loopStart) engine.loopStart to engine.loopEnd
                                     else 0L to tape.length
                        thread {
                            engine.bounce(src, target, s, e)
                            runOnUiThread { toast("Bounce terminé sur la piste ${target + 1}") }
                        }
                    }.show()
            }.setNegativeButton("Annuler", null).show()
    }

    private fun latencyDialog() {
        val sr = engine.sampleRate
        val lbl = TextView(this).apply { setTextColor(Ui.TEXT); setPadding(dp(20), dp(12), dp(20), 0) }
        fun upd(ms: Int) { lbl.text = "Décalage des prises : $ms ms\n(augmente si tes prises sonnent en retard)" }
        val cur = engine.latencyFrames * 1000 / sr
        upd(cur)
        val bar = SeekBar(this).apply {
            max = 400; progress = cur
            setOnSeekBarChangeListener(simple { upd(it); engine.latencyFrames = it * sr / 1000 })
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(lbl); addView(bar); setPadding(0, 0, 0, dp(8)) }
        AlertDialog.Builder(this).setView(box).setPositiveButton("OK", null).show()
    }

    private fun clearTrack() {
        val t = arranger.currentTrack
        AlertDialog.Builder(this).setMessage("Effacer tout le contenu de la piste ${t + 1} ?")
            .setPositiveButton("Effacer") { _, _ -> engine.edit { tp -> Tape(tp.clips.filter { it.track != t }) } }
            .setNegativeButton("Annuler", null).show()
    }

    companion object {
        private const val REQ_CAPTURE = 77
        private const val MODE_MIC = "mic"
        private const val MODE_USB = "usb"
        private const val MODE_OTHER = "other"
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
