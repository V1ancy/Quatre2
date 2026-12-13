package app.quatre.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import app.quatre.audio.Engine
import app.quatre.audio.RadioBrowser
import app.quatre.audio.Station
import org.json.JSONArray
import kotlin.concurrent.thread

/**
 * Radio web : écran de recherche (Radio Browser), favoris, et barre de contrôle sous l'en-tête.
 * La radio devient l'entrée de Quatre : ● l'enregistre sur la piste armée.
 */
class RadioUi(private val act: Activity, private val engine: Engine, private val onStateChanged: () -> Unit) {
    private val prefs = act.getSharedPreferences("radio", Context.MODE_PRIVATE)
    private var list: List<Station> = emptyList()       // liste parcourue par ◀ ▶
    private var index = 0
    val favorites = ArrayList<Station>()

    lateinit var bar: LinearLayout
        private set
    private lateinit var nameView: TextView
    private lateinit var starBtn: Ui.Btn
    private lateinit var pauseBtn: Ui.Btn
    /** En pause : la station reste choisie, le flux est coupé (silence) ; ⏯ reprend en direct. */
    var paused = false
        private set
    private var pausedStation: Station? = null

    init {
        try {
            val arr = JSONArray(prefs.getString("favs", "[]"))
            for (i in 0 until arr.length()) favorites.add(Station.fromJson(arr.getJSONObject(i)))
        } catch (_: Exception) {}
        engine.radio.onError = { msg -> act.runOnUiThread { toast("Radio : $msg — essaie une autre station") } }
    }

    private fun dp(v: Int) = Ui.dpi(act, v)
    private fun toast(s: String) = Toast.makeText(act, s, Toast.LENGTH_SHORT).show()

    private fun saveFavs() {
        val arr = JSONArray(); favorites.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("favs", arr.toString()).apply()
    }

    private fun isFav(s: Station) = favorites.any { it.uuid == s.uuid }

    private fun toggleFav(s: Station) {
        if (isFav(s)) favorites.removeAll { it.uuid == s.uuid } else favorites.add(0, s)
        saveFavs()
    }

    // ------------------------------------------------------------------ barre radio
    fun buildBar(): View {
        bar = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.bg(Ui.TEXT, Ui.dp(act, 6f))
            setPadding(dp(8), dp(4), dp(4), dp(4))
            visibility = View.GONE
        }
        nameView = TextView(act).apply {
            setTextColor(Ui.PANEL); textSize = 11f; typeface = Ui.MONO_BOLD
            isSingleLine = true; ellipsize = TextUtils.TruncateAt.MARQUEE; marqueeRepeatLimit = -1; isSelected = true
            setOnClickListener { openBrowser() }
        }
        bar.addView(nameView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun small(label: String, f: (Ui.Btn) -> Unit) = Ui.Btn(act, label, Ui.AMBER, f).apply {
            textSize = 11f; setPadding(dp(8), dp(4), dp(8), dp(4))
        }.also { bar.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginStart = dp(4) }) }
        small("◀") { step(-1) }
        pauseBtn = small("❚❚") { togglePause() }
        small("▶") { step(1) }
        starBtn = small("☆") { val s = engine.radio.station ?: return@small; toggleFav(s); refreshBar() }
        small("✕") { stop() }
        return bar
    }

    private fun togglePause() {
        if (!paused) {
            pausedStation = engine.radio.station ?: return
            paused = true
            engine.radio.stop()
        } else {
            paused = false
            pausedStation?.let { engine.radio.play(it) }
        }
        refreshBar()
    }

    private fun refreshBar() {
        val s = engine.radio.station ?: pausedStation.takeIf { paused }
        bar.visibility = if (engine.radioOn && s != null) View.VISIBLE else View.GONE
        if (s != null) {
            nameView.text = "📻  ${s.name}" + if (s.country.isNotBlank()) "  ·  ${s.country}" else ""
            starBtn.text = if (isFav(s)) "★" else "☆"; starBtn.on = isFav(s)
            pauseBtn.text = if (paused) "▶" else "❚❚"; pauseBtn.on = paused
            if (paused) nameView.text = "❚❚  " + nameView.text.toString().removePrefix("📻  ")
        }
    }

    fun refresh() { if (::bar.isInitialized) refreshBar() }

    private var lastPlaying: Boolean? = null
    private var connectSince = 0L
    /** Appelé à chaque frame : affiche « connexion… » tant que la station ne joue pas. */
    fun tick() {
        if (!::bar.isInitialized || bar.visibility != View.VISIBLE || paused) return
        val playing = engine.radioPlaying
        if (playing != lastPlaying) {
            lastPlaying = playing
            if (!playing) connectSince = android.os.SystemClock.uptimeMillis()
            refreshBar()
        }
        if (!playing && connectSince > 0) {
            val secs = (android.os.SystemClock.uptimeMillis() - connectSince) / 1000
            val base = engine.radio.station?.name ?: return
            nameView.text = "📻  $base  ·  connexion…" + if (secs >= 6) " (station lente : ▶ pour passer)" else ""
        }
    }

    // ------------------------------------------------------------------ lecture
    fun play(s: Station, from: List<Station>) {
        paused = false; pausedStation = null
        list = from; index = from.indexOfFirst { it.uuid == s.uuid }.coerceAtLeast(0)
        engine.radioStatic = engine.sampleRate * 2 / 5       // court souffle de changement de station
        engine.radio.play(s)
        engine.radioOn = true
        refreshBar(); onStateChanged()
    }

    private fun step(d: Int) {
        if (list.isEmpty()) { openBrowser(); return }
        index = (index + d + list.size) % list.size
        play(list[index], list)
    }

    fun stop() {
        paused = false; pausedStation = null
        engine.radioOn = false
        engine.radio.stop()
        refreshBar(); onStateChanged()
    }

    // ------------------------------------------------------------------ écran radio
    private var lastKeyword = ""
    private var mapCache: List<Station> = emptyList()
    private var mapCacheKey: String? = null

    /** Écran radio : un seul champ de mots-clés, LISTE ou CARTE du monde, et RANDOM. */
    fun openBrowser() {
        val root = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(10)); setBackgroundColor(Ui.BG) }
        lateinit var dlg: android.app.Dialog

        // en-tête : titre + fermer
        val head = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(act).apply { text = "RADIO"; setTextColor(Ui.TEXT); textSize = 14f; typeface = Ui.MONO_BOLD; letterSpacing = 0.08f },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(Ui.Btn(act, "✕") { dlg.dismiss() }.apply { textSize = 12f; setPadding(dp(12), dp(6), dp(12), dp(6)) })
        root.addView(head)

        // mots-clés
        val input = EditText(act).apply {
            hint = "mots-clés : jazz, fip, japan, ambient…"; isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_SEARCH
            setText(lastKeyword); setTextColor(Ui.TEXT); typeface = Ui.MONO
            background = Ui.bg(Ui.PANEL, Ui.dp(act, 6f), dp(1), Ui.TEXT); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        // suggestions en un toucher
        val chips = LinearLayout(act)
        val chipScroll = android.widget.HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(chips) }
        root.addView(chipScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        // LISTE / CARTE
        val seg = LinearLayout(act).apply { background = Ui.bg(Ui.PANEL, Ui.dp(act, 4f), dp(1), Ui.TEXT) }
        root.addView(seg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30)).apply { topMargin = dp(10) })
        val status = TextView(act).apply { setTextColor(Ui.DIM); textSize = 11f; setPadding(0, dp(6), 0, dp(4)) }
        root.addView(status)

        val content = android.widget.FrameLayout(act)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        var shown: List<Station> = favorites.toList()
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(p: Int) = shown[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
                val st = shown[p]
                val row = (cv as? LinearLayout) ?: LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(9), dp(4), dp(9))
                    addView(TextView(act).apply { setTextColor(Ui.TEXT); textSize = 14f; typeface = Ui.MONO_BOLD; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END })
                    addView(TextView(act).apply { setTextColor(Ui.DIM); textSize = 11f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END })
                }
                (row.getChildAt(0) as TextView).text = (if (isFav(st)) "★ " else "") + st.name
                (row.getChildAt(1) as TextView).text = st.subtitle
                return row
            }
        }
        val lv = ListView(act).apply { this.adapter = adapter; divider = null }
        val map = RadioMapView(act).apply { current = engine.radio.station }
        content.addView(lv); content.addView(map)
        val progress = ProgressBar(act).apply { visibility = View.GONE; isIndeterminate = true }
        content.addView(progress, android.widget.FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))

        // bas : RANDOM
        val bottom = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        val randomBtn = Ui.Btn(act, "🎲  RANDOM") { }.apply { textSize = 14f; on = true }
        bottom.addView(randomBtn, LinearLayout.LayoutParams(0, dp(52), 1f))
        root.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        var mapMode = prefs.getBoolean("mapMode", false)
        val segs = ArrayList<TextView>()
        fun setStatus(t: String) { status.text = t }

        fun loadList(k: String) {
            if (k.isBlank()) { shown = favorites.toList(); adapter.notifyDataSetChanged()
                setStatus(if (favorites.isEmpty()) "Tape un mot-clé ou touche une suggestion" else "★ Favoris — appui long pour retirer"); return }
            progress.visibility = View.VISIBLE; setStatus("Recherche « $k »…")
            thread {
                try {
                    val res = RadioBrowser.keyword(k)
                    act.runOnUiThread { progress.visibility = View.GONE; shown = res; adapter.notifyDataSetChanged()
                        setStatus("${res.size} stations — toucher pour écouter, appui long = favori") }
                } catch (e: Exception) {
                    act.runOnUiThread { progress.visibility = View.GONE; shown = emptyList(); adapter.notifyDataSetChanged(); setStatus("Rien trouvé (ou pas de connexion)") }
                }
            }
        }

        fun loadMap(k: String) {
            map.keyword = k
            val key = k.trim().lowercase()
            if (mapCacheKey == key && mapCache.isNotEmpty()) { map.stations = mapCache; setStatus(mapStatus(k, mapCache)); return }
            progress.visibility = View.VISIBLE; setStatus("Chargement de la carte…")
            thread {
                try {
                    val res = RadioBrowser.keyword(k, geoOnly = true, limit = if (k.isBlank()) 2500 else 900)
                    act.runOnUiThread { progress.visibility = View.GONE; mapCache = res; mapCacheKey = key; map.stations = res; setStatus(mapStatus(k, res)) }
                } catch (e: Exception) {
                    act.runOnUiThread { progress.visibility = View.GONE; setStatus("Carte indisponible (pas de connexion ?)") }
                }
            }
        }

        fun search(k: String) {
            lastKeyword = k.trim()
            if (mapMode) loadMap(lastKeyword) else loadList(lastKeyword)
        }

        fun setMode(m: Boolean) {
            mapMode = m; prefs.edit().putBoolean("mapMode", m).apply()
            segs.forEachIndexed { i, v -> val on = (i == 1) == m; v.setBackgroundColor(if (on) Ui.TEXT else 0); v.setTextColor(if (on) Ui.PANEL else Ui.TEXT) }
            lv.visibility = if (m) View.GONE else View.VISIBLE
            map.visibility = if (m) View.VISIBLE else View.GONE
            search(input.text.toString())
        }
        listOf("LISTE", "CARTE").forEachIndexed { i, name ->
            val t = TextView(act).apply { text = name; gravity = Gravity.CENTER; textSize = 10f; typeface = Ui.MONO_BOLD; setOnClickListener { setMode(i == 1) } }
            segs.add(t); seg.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }

        val suggestions = listOf("★", "jazz", "ambient", "electronic", "classical", "hip-hop", "soul", "world", "lofi", "experimental", "talk", "france", "japan", "brazil")
        for (w in suggestions) {
            chips.addView(Ui.Btn(act, w) {
                if (w == "★") { input.setText(""); mapMode = false; setMode(false); return@Btn }
                input.setText(w); search(w)
            }.apply { textSize = 11f; setPadding(dp(10), dp(5), dp(10), dp(5)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5) })
        }

        input.setOnEditorActionListener { _, _, _ -> search(input.text.toString()); true }
        lv.setOnItemClickListener { _, _, p, _ -> play(shown[p], shown); map.current = shown[p]; dlg.dismiss() }
        lv.setOnItemLongClickListener { _, _, p, _ ->
            toggleFav(shown[p]); adapter.notifyDataSetChanged(); refreshBar()
            toast(if (isFav(shown[p])) "Ajoutée aux favoris" else "Retirée des favoris"); true
        }
        // sur la carte, toucher une station la fait jouer tout de suite (on reste sur la carte pour se promener)
        map.onPick = { st -> play(st, map.stations.filter { it.matches(map.keyword) }); setStatus("▶ ${st.name} — ${st.subtitle}") }

        randomBtn.setOnClickListener {
            randomBtn.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            val k = input.text.toString().trim()
            val pool = if (mapMode) map.stations.filter { it.matches(k) } else shown
            if (pool.isEmpty()) {
                // rien de chargé : on va chercher, puis on tire au sort
                progress.visibility = View.VISIBLE; setStatus("Tirage au sort…")
                thread {
                    try {
                        val res = RadioBrowser.keyword(k, limit = 200)
                        act.runOnUiThread {
                            progress.visibility = View.GONE
                            if (res.isNotEmpty()) { val st = res.random(); play(st, res); map.current = st; if (st.hasGeo) map.centerOn(st); setStatus("🎲 ${st.name} — ${st.subtitle}") }
                            else setStatus("Rien trouvé")
                        }
                    } catch (e: Exception) { act.runOnUiThread { progress.visibility = View.GONE; setStatus("Pas de connexion ?") } }
                }
            } else {
                val st = pool.random()
                play(st, pool); map.current = st; if (st.hasGeo) map.centerOn(st)
                setStatus("🎲 ${st.name} — ${st.subtitle}")
            }
        }

        // panneau sur le haut de l'écran : le transport reste visible et utilisable en dessous
        // fenêtre flottante sur le haut de l'écran : le transport reste visible et utilisable dessous
        dlg = android.app.Dialog(act, android.R.style.Theme_Material_Light_Dialog_NoActionBar)
        dlg.setContentView(root)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
        dlg.window?.let { w ->
            val h = (act.resources.displayMetrics.heightPixels * 0.62f).toInt()
            w.setBackgroundDrawable(Ui.bg(Ui.BG, 0f, dp(1), Ui.TEXT))
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, h)
            w.setGravity(Gravity.TOP)
            w.attributes = w.attributes.apply { y = 0; horizontalMargin = 0f }
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        setMode(mapMode)
    }

    private fun mapStatus(k: String, all: List<Station>): String {
        val n = all.count { it.matches(k) }
        return if (k.isBlank()) "$n stations sur la carte — glisse, pince, touche un point pour écouter"
               else "$n stations « $k » — touche un point, ou RANDOM"
    }
}
