package com.smscleaner

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

// Small UI kit on plain Android views (no extra libraries). Colors come from res/values(-night)/colors.xml.

fun Context.col(id: Int) = getColor(id)

fun Context.label(s: CharSequence, sp: Float = 16f, color: Int = col(R.color.text), bold: Boolean = false, lines: Int = 0) =
    TextView(this).apply {
        text = s
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

fun <T : View> Context.ripple(v: T): T = v.apply {
    val tv = TypedValue()
    theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
    foreground = getDrawable(tv.resourceId)
}

private val AVATAR_COLORS = longArrayOf(0xFF1683FB, 0xFF22A45D, 0xFFF08A00, 0xFF8E5CF7, 0xFFF2453D, 0xFF10A7C2, 0xFFE0569B)

/** Round initial badge: a soft tint of the sender's color with the initial in full color (reads well in light and dark).
 *  Business senders ("VM-AMAZON-S") use their brand's initial. */
fun Context.avatar(name: String, sizeDp: Int = 48) = TextView(this).apply {
    val base = if ('-' in name) groupKey(name) else name
    val c = AVATAR_COLORS[Math.floorMod(base.hashCode(), AVATAR_COLORS.size)].toInt()
    text = base.firstOrNull { it.isLetter() }?.uppercaseChar()?.toString() ?: "#"
    gravity = Gravity.CENTER
    setTextColor(c)
    textSize = sizeDp / 2.5f
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor((c and 0x00FFFFFF) or 0x2E000000)
    }
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
}

/** A tinted vector icon from res/drawable. */
fun Context.icon(res: Int, tint: Int) = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.CENTER
}

/** Round tappable icon, optionally on a filled circle. */
fun Context.iconButton(res: Int, tint: Int, desc: String, bg: Int? = null, sizeDp: Int = 44, onClick: () -> Unit) =
    icon(res, tint).apply {
        contentDescription = desc
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg ?: 0) }
        foreground = this@iconButton.getDrawable(TypedValue().also {
            theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
        }.resourceId)
        setOnClickListener { onClick() }
    }

fun Context.pill(text: String, bg: Int, fg: Int, onClick: () -> Unit) = ripple(label(text, 15f, fg, bold = true).apply {
    gravity = Gravity.CENTER
    setPadding(dp(20), dp(12), dp(20), dp(12))
    background = rounded(bg, dp(24).toFloat())
    setOnClickListener { onClick() }
})

fun Context.card(color: Int = col(R.color.surface)) = vbox(dp(18)).apply { background = rounded(color, dp(18).toFloat()) }

fun Context.cardLp() = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(6), dp(16), dp(6)) }

fun Context.checkBox(ticked: Boolean) = CheckBox(this).apply {
    isChecked = ticked
    buttonTintList = ColorStateList.valueOf(col(R.color.accent))
    setTextColor(col(R.color.text))
}

fun Activity.topBar(title: String, subtitle: String? = null, back: Boolean = false, big: Boolean = false,
                    leading: View? = null, action: View? = null) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    // Big: a large page title with breathing room above it, like a phone's built-in Messages app.
    setPadding(dp(if (back) 6 else 24), dp(if (big) 36 else 8), dp(if (big) 16 else 12), dp(if (big) 14 else 8))
    if (back) addView(iconButton(R.drawable.ic_back, col(R.color.text), "Back") { finish() },
        LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(4) })
    leading?.let { addView(it); (it.layoutParams as? LinearLayout.LayoutParams)?.rightMargin = dp(12) }
    addView(vbox().apply {
        addView(label(title, if (big) 34f else 18f, bold = true, lines = 1))
        subtitle?.let { addView(label(it, 13f, col(R.color.subtext), lines = 1)) }
    }, LinearLayout.LayoutParams(0, -2, 1f))
    action?.let { addView(it) }
}

/** Shows [root] edge to edge and pads it clear of the status bar, navigation bar and keyboard. */
fun Activity.setScreen(root: View) {
    root.setBackgroundColor(col(R.color.bg))
    setContentView(root)
    if (Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsets.CONSUMED
        }
    }
}

/** Stands in for the top bar while items are selected: ✕, "N selected", Select all, Delete. */
class SelectionBar(a: Activity, onClose: () -> Unit, onAll: () -> Unit, onDelete: () -> Unit) {
    private val count = a.label("", 18f, bold = true)
    private val allLabel = a.label("Select all", 14f, a.col(R.color.accent), bold = true)
    val view = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(a.dp(4), a.dp(10), a.dp(12), a.dp(10))
        visibility = View.GONE
        background = rounded(a.col(R.color.selected), a.dp(16).toFloat())
        addView(a.iconButton(R.drawable.ic_close, a.col(R.color.text), "Cancel selection") { onClose() })
        addView(count, LinearLayout.LayoutParams(0, -2, 1f))
        addView(a.ripple(allLabel.apply {
            setPadding(a.dp(10), a.dp(8), a.dp(12), a.dp(8))
            setOnClickListener { onAll() }
        }))
        addView(a.pill("🗑 Delete", a.col(R.color.danger), a.col(R.color.onDanger)) { onDelete() }
            .apply { setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(8)) })
    }

    fun show(n: Int, all: String = "Select all") {
        view.visibility = if (n > 0) View.VISIBLE else View.GONE
        count.text = "$n selected"
        allLabel.text = all
    }
}
