package app.quatre.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.View

/** Icônes au trait, dessinées dans une grille 24×24 (même esprit que la maquette). */
object Icons {
    enum class Id { CUT, LIFT, DROP, DUP, DEL, REV, GAIN, SPEED, FADE, UNDO, REDO, METRO, MAGNET, PHONES,
        RESAMPLE, PUNCH, LOOP, MENU, TO_START, PLAY_REV, STOP, PLAY, PAUSE, REC, FADER, KEYS }

    private val path = Path()
    private val r = RectF()

    /** Dessine l'icône centrée en (cx, cy), taille `size` px, couleur déjà réglée dans `p`. */
    fun draw(c: Canvas, id: Id, cx: Float, cy: Float, size: Float, p: Paint, recColor: Int = Ui.RED) {
        val s = size / 24f
        c.save()
        c.translate(cx - size / 2, cy - size / 2)
        c.scale(s, s)
        val col = p.color
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.8f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        fun line(vararg pts: Float) {
            path.reset(); path.moveTo(pts[0], pts[1])
            var i = 2; while (i < pts.size) { path.lineTo(pts[i], pts[i + 1]); i += 2 }
            c.drawPath(path, p)
        }
        fun closed(vararg pts: Float) {
            path.reset(); path.moveTo(pts[0], pts[1])
            var i = 2; while (i < pts.size) { path.lineTo(pts[i], pts[i + 1]); i += 2 }
            path.close(); c.drawPath(path, p)
        }
        fun fill(f: () -> Unit) { p.style = Paint.Style.FILL; f(); p.style = Paint.Style.STROKE }
        fun arc(l: Float, t: Float, rr: Float, b: Float, start: Float, sweep: Float) {
            r.set(l, t, rr, b); c.drawArc(r, start, sweep, false, p)
        }
        when (id) {
            Id.CUT -> { c.drawCircle(6f, 6f, 3f, p); c.drawCircle(6f, 18f, 3f, p); line(8.5f, 7.5f, 20f, 18f); line(8.5f, 16.5f, 20f, 6f) }
            Id.LIFT -> { line(12f, 15f, 12f, 3f); line(7f, 8f, 12f, 3f, 17f, 8f); line(4f, 15f, 4f, 20f, 20f, 20f, 20f, 15f) }
            Id.DROP -> { line(12f, 3f, 12f, 15f); line(7f, 10f, 12f, 15f, 17f, 10f); line(4f, 15f, 4f, 20f, 20f, 20f, 20f, 15f) }
            Id.DUP -> { r.set(8f, 8f, 20f, 20f); c.drawRoundRect(r, 1f, 1f, p); line(4f, 16f, 4f, 4f, 16f, 4f) }
            Id.DEL -> { line(4f, 7f, 20f, 7f); line(9f, 7f, 9f, 4f, 15f, 4f, 15f, 7f); line(6f, 7f, 7f, 20f, 17f, 20f, 18f, 7f) }
            Id.REV -> { line(20f, 12f, 4f, 12f); line(10f, 6f, 4f, 12f, 10f, 18f) }
            Id.GAIN -> { closed(4f, 10f, 4f, 14f, 8f, 14f, 13f, 18f, 13f, 6f, 8f, 10f); arc(13f, 8f, 21f, 16f, -60f, 120f) }
            Id.SPEED -> { arc(4f, 10f, 20f, 26f, 180f, 180f); line(12f, 18f, 16f, 12f) }
            Id.FADE -> { line(3f, 20f, 12f, 6f, 21f, 20f); line(3f, 20f, 21f, 20f) }
            Id.UNDO -> { line(9f, 14f, 4f, 9f, 9f, 4f); line(4f, 9f, 15f, 9f); arc(10f, 9f, 20f, 19f, -90f, 180f); line(15f, 19f, 12f, 19f) }
            Id.REDO -> { line(15f, 14f, 20f, 9f, 15f, 4f); line(20f, 9f, 9f, 9f); arc(4f, 9f, 14f, 19f, 90f, 180f); line(9f, 19f, 12f, 19f) }
            Id.METRO -> { closed(8f, 21f, 16f, 21f, 13f, 4f, 11f, 4f); line(12f, 15f, 18f, 6f) }
            Id.MAGNET -> { line(6f, 3f, 6f, 11f); arc(6f, 5f, 18f, 17f, 180f, -180f); line(18f, 11f, 18f, 3f); line(6f, 7f, 10f, 7f); line(14f, 7f, 18f, 7f) }
            Id.PHONES -> { line(4f, 15f, 4f, 12f); arc(4f, 4f, 20f, 20f, 180f, 180f); line(20f, 12f, 20f, 15f)
                r.set(3f, 15f, 7f, 21f); c.drawRoundRect(r, 1f, 1f, p); r.set(17f, 15f, 21f, 21f); c.drawRoundRect(r, 1f, 1f, p) }
            Id.RESAMPLE -> { arc(4f, 4f, 20f, 20f, -40f, 300f); line(20f, 4f, 20f, 9f, 15f, 9f); fill { c.drawCircle(12f, 12f, 2.5f, p) } }
            Id.PUNCH -> { line(3f, 12f, 7f, 12f); line(17f, 12f, 21f, 12f); p.color = recColor; fill { c.drawCircle(12f, 12f, 4f, p) }; p.color = col }
            Id.LOOP -> { line(17f, 2f, 20f, 5f, 17f, 8f); line(4f, 11f, 4f, 9f); arc(4f, 5f, 12f, 13f, 180f, 90f); line(8f, 5f, 20f, 5f)
                line(7f, 22f, 4f, 19f, 7f, 16f); line(20f, 13f, 20f, 15f); arc(12f, 11f, 20f, 19f, 0f, 90f); line(16f, 19f, 4f, 19f) }
            Id.MENU -> fill { c.drawCircle(5f, 12f, 1.6f, p); c.drawCircle(12f, 12f, 1.6f, p); c.drawCircle(19f, 12f, 1.6f, p) }
            Id.TO_START -> { line(5f, 4f, 5f, 20f); closed(19f, 4f, 9f, 12f, 19f, 20f) }
            Id.PLAY_REV -> { closed(12f, 5f, 3f, 12f, 12f, 19f); closed(21f, 5f, 12f, 12f, 21f, 19f) }
            Id.STOP -> { r.set(5f, 5f, 19f, 19f); c.drawRect(r, p) }
            Id.PLAY -> fill { path.reset(); path.moveTo(6f, 4f); path.lineTo(19f, 12f); path.lineTo(6f, 20f); path.close(); c.drawPath(path, p) }
            Id.PAUSE -> fill { c.drawRect(6f, 5f, 10f, 19f, p); c.drawRect(14f, 5f, 18f, 19f, p) }
            Id.FADER -> { line(12f, 3f, 12f, 21f); fill { r.set(8f, 10f, 16f, 14f); c.drawRoundRect(r, 1f, 1f, p) } }
            Id.KEYS -> { r.set(3f, 4f, 21f, 20f); c.drawRoundRect(r, 1f, 1f, p); line(8f, 4f, 8f, 14f); line(12f, 4f, 12f, 14f); line(16f, 4f, 16f, 14f) }
            Id.REC -> { p.color = recColor; fill { c.drawCircle(12f, 12f, 7f, p) }; p.color = col }
        }
        c.restore()
    }
}

/**
 * Bouton carré à icône (+ libellé optionnel en petites capitales), style « appareil » :
 * blanc cerclé de noir, plein quand il est allumé.
 */
class IconBtn(
    ctx: Context,
    var icon: Icons.Id,
    var label: String? = null,
    private val onColor: Int = Ui.AMBER,
    private val onClick: (IconBtn) -> Unit,
) : View(ctx) {
    var on = false
        set(v) { field = v; invalidate() }
    var iconSize = Ui.dp(ctx, 17f)
    /** Couleur du rond pour REC / PUNCH. */
    var recColor = Ui.RED
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; textSize = Ui.dp(ctx, 8f); typeface = Ui.MONO_BOLD; letterSpacing = 0.04f
    }
    private val rr = RectF()

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onClick(this) }
    }

    override fun setEnabled(enabled: Boolean) { super.setEnabled(enabled); alpha = if (enabled) 1f else 0.35f }

    override fun onDraw(c: Canvas) {
        val sw = Ui.dp(context, 1f)
        rr.set(sw / 2, sw / 2, width - sw / 2, height - sw / 2)
        val rad = Ui.dp(context, 4f)
        p.style = Paint.Style.FILL
        p.color = if (on) onColor else Ui.PANEL
        c.drawRoundRect(rr, rad, rad, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = sw; p.color = Ui.TEXT
        c.drawRoundRect(rr, rad, rad, p)
        val fg = if (on) Ui.ON_ACCENT else Ui.TEXT
        val lbl = label
        val rc = if (on && (icon == Icons.Id.REC || icon == Icons.Id.PUNCH)) Ui.ON_ACCENT else recColor
        if (!lbl.isNullOrEmpty() && width > height * 2.2f) {
            // bouton large : icône à gauche, libellé à droite
            t.textSize = Ui.dp(context, 9f)
            val tw = t.measureText(lbl); val gap = Ui.dp(context, 5f)
            val total = iconSize + gap + tw
            val x0 = (width - total) / 2
            p.color = fg
            Icons.draw(c, icon, x0 + iconSize / 2, height / 2f, iconSize, p, rc)
            t.color = fg; t.textAlign = Paint.Align.LEFT
            c.drawText(lbl, x0 + iconSize + gap, height / 2f + t.textSize * 0.36f, t)
            t.textAlign = Paint.Align.CENTER; t.textSize = Ui.dp(context, 8f)
            contentDescription = lbl
            return
        }
        val hasLabel = !lbl.isNullOrEmpty() && height > Ui.dp(context, 30f)
        val iconCy = if (hasLabel) height / 2f - t.textSize * 0.55f else height / 2f
        p.color = fg
        Icons.draw(c, icon, width / 2f, iconCy, iconSize, p, rc)
        if (hasLabel) {
            t.color = fg
            c.drawText(lbl!!, width / 2f, iconCy + iconSize / 2 + t.textSize + Ui.dp(context, 1f), t)
        }
        contentDescription = lbl ?: icon.name
    }
}

/** Petit bouton rond à lettre, dont l'état et la couleur sont lus en direct (M / S de la piste active). */
class RoundToggle(
    ctx: Context, private val letter: String,
    private val isOn: () -> Boolean, private val color: () -> Int, private val onClick: () -> Unit,
) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MONO_BOLD }
    init {
        isClickable = true
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onClick(); invalidate() }
        contentDescription = letter
    }
    override fun onDraw(c: Canvas) {
        val r = minOf(width, height) / 2f - Ui.dp(context, 1f)
        val on = isOn()
        p.style = Paint.Style.FILL; p.color = if (on) color() else Ui.PANEL
        c.drawCircle(width / 2f, height / 2f, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1f); p.color = if (on) color() else Ui.TEXT
        c.drawCircle(width / 2f, height / 2f, r, p)
        // liseré à la couleur de la piste active quand éteint
        if (!on) { p.color = color(); p.strokeWidth = Ui.dp(context, 2f); c.drawCircle(width / 2f, height / 2f, r - Ui.dp(context, 2.5f), p) }
        t.textSize = r * 0.95f; t.color = if (on) Ui.ON_ACCENT else Ui.TEXT
        c.drawText(letter, width / 2f, height / 2f + t.textSize * 0.36f, t)
    }
}
