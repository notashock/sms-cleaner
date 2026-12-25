package com.smscleaner

import android.app.Activity
import android.content.Intent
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
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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

fun Context.card(color: Int = col(R.color.surface)) = vbox(dp(18)).apply { background = rounded(color, dp(20).toFloat()) }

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
    setPadding(dp(if (back) 6 else 24), dp(if (big) 22 else 8), dp(if (big) 16 else 12), dp(if (big) 12 else 8))
    if (back) addView(iconButton(R.drawable.ic_back, col(R.color.text), "Back") { finish() },
        LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(4) })
    leading?.let { addView(it); (it.layoutParams as? LinearLayout.LayoutParams)?.rightMargin = dp(12) }
    addView(vbox().apply {
        addView(label(title, if (big) 32f else 18f, bold = true, lines = 1).apply { if (big) letterSpacing = -0.02f })
        subtitle?.let { addView(label(it, 13f, col(R.color.subtext), lines = 1)) }
    }, LinearLayout.LayoutParams(0, -2, 1f))
    action?.let { addView(it) }
}

/** The app's three places, always one tap apart. */
enum class Tab(val title: String, val icon: Int, val screen: Class<out Activity>) {
    CHATS("Chats", R.drawable.ic_chat, MainActivity::class.java),
    HIGHLIGHTS("Highlights", R.drawable.ic_cards, HighlightsActivity::class.java),
    CLEANUP("Clean up", R.drawable.ic_sparkle, CleanupActivity::class.java),
}

/** Floating tab bar at the bottom of the three main screens. Chats is always underneath, so Back returns to it. */
class TabBar(private val a: Activity, private val current: Tab) {
    private val badge = a.label("", 10f, a.col(R.color.onDanger), bold = true).apply {
        gravity = Gravity.CENTER
        minWidth = a.dp(17)
        setPadding(a.dp(4), a.dp(1), a.dp(4), a.dp(1))
        background = rounded(a.col(R.color.danger), a.dp(9).toFloat())
        visibility = View.GONE
    }
    private val cleanupItem: View
    val view = LinearLayout(a).apply {
        background = rounded(a.col(R.color.surface), a.dp(26).toFloat())
        elevation = a.dp(5).toFloat()
        setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(6))
        layoutParams = LinearLayout.LayoutParams(-1, a.dp(64)).apply { setMargins(a.dp(16), a.dp(6), a.dp(16), a.dp(12)) }
    }

    init {
        val items = Tab.values().associateWith { item(it) }
        items.values.forEach { view.addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
        cleanupItem = items.getValue(Tab.CLEANUP)
    }

    private fun item(tab: Tab): View {
        val on = tab == current
        val tint = a.col(if (on) R.color.accent else R.color.subtext)
        return a.ripple(FrameLayout(a)).apply {
            if (on) background = rounded(a.col(R.color.selected), a.dp(20).toFloat())
            clipToOutline = on
            addView(a.vbox().apply {
                gravity = Gravity.CENTER
                addView(a.icon(tab.icon, tint), LinearLayout.LayoutParams(a.dp(24), a.dp(24)))
                addView(a.label(tab.title, 11f, tint, bold = true).apply { setPadding(0, a.dp(2), 0, 0) }, LinearLayout.LayoutParams(-2, -2))
            }, FrameLayout.LayoutParams(-1, -1))
            if (tab == Tab.CLEANUP) addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { leftMargin = a.dp(26); topMargin = a.dp(3) })
            contentDescription = tab.title
            isSelected = on
            setOnClickListener { if (!on) go(tab) }
        }
    }

    /** How many texts look like junk. */
    fun setJunk(n: Int) {
        badge.visibility = if (n > 0) View.VISIBLE else View.GONE
        badge.text = if (n > 99) "99+" else "$n"
        cleanupItem.contentDescription = Tab.CLEANUP.title + if (n > 0) ", $n texts look like junk" else ""
    }

    @Suppress("DEPRECATION")
    private fun go(tab: Tab) {
        if (tab != Tab.CHATS) a.startActivity(Intent(a, tab.screen))
        if (current != Tab.CHATS) a.finish()
        a.overridePendingTransition(0, 0)
    }
}

/** A sideways-scrolling row of filter chips; one is always on. */
class ChipRow(private val a: Activity, private val onPick: (Int) -> Unit) {
    private val row = LinearLayout(a).apply { setPadding(a.dp(16), 0, a.dp(8), 0) }
    val view = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(row) }

    fun show(labels: List<String>, on: Int) {
        row.removeAllViews()
        labels.forEachIndexed { i, s ->
            row.addView(a.pill(s, a.col(if (i == on) R.color.text else R.color.chip), a.col(if (i == on) R.color.bg else R.color.text)) { onPick(i) }.apply {
                textSize = 14f
                setPadding(a.dp(14), a.dp(9), a.dp(14), a.dp(9))
                isSelected = i == on
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = a.dp(7) })
        }
        // Bring a half-hidden chip fully into view.
        view.post { row.getChildAt(on)?.let { view.requestChildRectangleOnScreen(row, android.graphics.Rect(it.left - a.dp(24), 0, it.right + a.dp(24), it.height), false) } }
    }
}

/** Shows [root] edge to edge and pads it clear of the status bar, navigation bar and keyboard.
 *  [hideWhenTyping] (the tab bar) steps aside while the keyboard is up. */
fun Activity.setScreen(root: View, hideWhenTyping: View? = null) {
    root.setBackgroundColor(col(R.color.bg))
    setContentView(root)
    if (Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            hideWhenTyping?.visibility = if (insets.isVisible(WindowInsets.Type.ime())) View.GONE else View.VISIBLE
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
