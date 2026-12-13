package app.quatre.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.TextView

object Ui {
    // Thème clair « appareil » : châssis gris clair, blanc, noir, orange
    val BG = Color.parseColor("#ECEBE7")
    val PANEL = Color.parseColor("#FFFFFF")
    val PANEL2 = Color.parseColor("#F2F1ED")
    val LINE = Color.parseColor("#C9C7C1")
    val TEXT = Color.parseColor("#111111")
    val DIM = Color.parseColor("#8A8883")
    val AMBER = Color.parseColor("#FF5A1F")   // orange d'accent
    val RED = Color.parseColor("#FF2A12")     // enregistrement
    val ON_ACCENT = Color.WHITE
    val TRACK = intArrayOf(
        Color.parseColor("#111111"),   // noir
        Color.parseColor("#FF5A1F"),   // orange
        Color.parseColor("#7D7B76"),   // gris
        Color.parseColor("#FFA45C"),   // orange clair
    )
    var MONO: Typeface = Typeface.MONOSPACE
        private set
    var MONO_BOLD: Typeface = Typeface.DEFAULT_BOLD
        private set

    fun init(ctx: Context) {
        try {
            MONO = ctx.resources.getFont(app.quatre.R.font.spacemono_regular)
            MONO_BOLD = ctx.resources.getFont(app.quatre.R.font.spacemono_bold)
        } catch (_: Exception) { }
    }

    fun withAlpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a shl 24)

    fun dp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density
    fun dpi(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun bg(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    /** Bouton texte simple et compact, avec état « allumé ». */
    class Btn(ctx: Context, label: String, private val onColor: Int = AMBER, onClick: (Btn) -> Unit) : TextView(ctx) {
        var on = false
            set(v) { field = v; refresh() }
        init {
            text = label
            gravity = Gravity.CENTER
            textSize = 12f
            isAllCaps = true
            letterSpacing = 0.04f
            typeface = MONO_BOLD
            val p = dpi(ctx, 10)
            setPadding(p, dpi(ctx, 9), p, dpi(ctx, 9))
            isClickable = true
            setOnClickListener { onClick(this) }
            refresh()
        }
        private fun refresh() {
            background = bg(if (on) onColor else PANEL, dp(context, 4f), dpi(context, 1), if (on) onColor else TEXT)
            setTextColor(if (on) ON_ACCENT else TEXT)
        }
    }
}
