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

private val AVATAR_COLORS = longArrayOf(0xFF1A73E8, 0xFF188038, 0xFFE37400, 0xFFA142F4, 0xFFD93025, 0xFF12B5CB, 0xFFC5221F)

/** Round initial badge; business senders ("VM-AMAZON-S") use their brand's initial. */
fun Context.avatar(name: String, sizeDp: Int = 44) = TextView(this).apply {
    val base = if ('-' in name) groupKey(name) else name
    text = base.firstOrNull { it.isLetter() }?.uppercaseChar()?.toString() ?: "#"
    gravity = Gravity.CENTER
    setTextColor(0xFFFFFFFF.toInt())
    textSize = sizeDp / 2.4f
    typeface = Typeface.DEFAULT_BOLD
    background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(AVATAR_COLORS[Math.floorMod(base.hashCode(), AVATAR_COLORS.size)].toInt())
    }
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
}

fun Context.pill(text: String, bg: Int, fg: Int, onClick: () -> Unit) = ripple(label(text, 15f, fg, bold = true).apply {
    gravity = Gravity.CENTER
    setPadding(dp(20), dp(12), dp(20), dp(12))
    background = rounded(bg, dp(24).toFloat())
    setOnClickListener { onClick() }
})

fun Context.card(color: Int = col(R.color.surface)) = vbox(dp(16)).apply { background = rounded(color, dp(20).toFloat()) }

fun Context.cardLp() = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(6), dp(16), dp(6)) }

fun Context.checkBox(ticked: Boolean) = CheckBox(this).apply {
    isChecked = ticked
    buttonTintList = ColorStateList.valueOf(col(R.color.accent))
    setTextColor(col(R.color.text))
}

fun Activity.topBar(title: String, subtitle: String? = null, back: Boolean = false, big: Boolean = false,
                    leading: View? = null, action: View? = null) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(if (back) 4 else 20), dp(if (big) 20 else 8), dp(12), dp(8))
    if (back) addView(ripple(label("←", 22f).apply {
        setPadding(dp(14), dp(8), dp(14), dp(8))
        contentDescription = "Back"
        setOnClickListener { finish() }
    }))
    leading?.let { addView(it); (it.layoutParams as? LinearLayout.LayoutParams)?.rightMargin = dp(12) }
    addView(vbox().apply {
        addView(label(title, if (big) 30f else 19f, bold = true, lines = 1))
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
        addView(a.ripple(a.label("✕", 20f).apply {
            setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8))
            contentDescription = "Cancel selection"
            setOnClickListener { onClose() }
        }))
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
