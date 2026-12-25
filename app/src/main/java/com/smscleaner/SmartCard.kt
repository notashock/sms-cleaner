package com.smscleaner

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.PersistableBundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

// Draws a Parsed text as a card. Each kind looks like the thing it is: code tiles, an amount, a tracker, a ticket.

fun Parsed.icon() = when (this) {
    is Parsed.Otp -> R.drawable.ic_key
    is Parsed.Money -> R.drawable.ic_rupee
    is Parsed.Bill -> R.drawable.ic_bill
    is Parsed.Order -> R.drawable.ic_box
    is Parsed.Trip -> when (kind) { "Flight" -> R.drawable.ic_flight; "Bus" -> R.drawable.ic_bus; else -> R.drawable.ic_train }
}

fun Parsed.tint() = when (this) {
    is Parsed.Otp -> R.color.otp
    is Parsed.Money -> R.color.money
    is Parsed.Bill -> R.color.bill
    is Parsed.Order -> R.color.order
    is Parsed.Trip -> R.color.travel
}

private fun Parsed.kindName() = when (this) {
    is Parsed.Otp -> "One-time code"
    is Parsed.Money -> if (failed) "Payment failed" else if (credit) "Money in" else "Money out"
    is Parsed.Bill -> title
    is Parsed.Order -> "Order"
    is Parsed.Trip -> number?.let { "$kind $it" } ?: kind
}

private fun soft(color: Int, alpha: Int = 0x22) = (color and 0x00FFFFFF) or (alpha shl 24)

/**
 * [time]: how to show [date]. [from]: the sender's name, or null inside its own chat. Tapping shows the original text, unless [onTap] returns true
 * (it handled the tap itself, e.g. while selecting).
 */
fun Context.smartCard(p: Parsed, body: String, date: Long, time: String, from: String?, onTap: () -> Boolean = { false },
                      onOpenChat: (() -> Unit)? = null): View {
    val sub = col(R.color.subtext)
    val tint = col(p.tint())
    val original = vbox().apply {
        visibility = View.GONE
        setPadding(0, dp(12), 0, 0)
        addView(label(body, 14f, sub).apply { setLineSpacing(0f, 1.15f) })
        onOpenChat?.let { open ->
            addView(ripple(label("Open chat", 14f, col(R.color.accent), bold = true)).apply {
                setPadding(0, dp(12), dp(16), dp(4))
                setOnClickListener { open() }
            }, LinearLayout.LayoutParams(-2, -2))
        }
    }
    val hint = label("Show text", 12f, sub, bold = true)
    val header = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(icon(p.icon(), tint).apply { background = rounded(soft(tint), dp(11).toFloat()) }, LinearLayout.LayoutParams(dp(36), dp(36)))
        addView(vbox().apply {
            setPadding(dp(11), 0, dp(8), 0)
            addView(label(from ?: p.kindName(), 15f, bold = true, lines = 1))
            addView(label(listOfNotNull(p.kindName().takeIf { from != null }, time).joinToString(" · "), 12f, sub, lines = 1))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(hint)
    }
    val content = vbox().apply {
        setPadding(dp(16), dp(14), dp(16), dp(16))
        addView(header)
    }
    val trip = p as? Parsed.Trip
    when (p) {
        is Parsed.Otp -> otpBody(content, p, date, tint)
        is Parsed.Money -> moneyBody(content, p)
        is Parsed.Bill -> billBody(content, p, tint)
        is Parsed.Order -> orderBody(content, p, tint)
        is Parsed.Trip -> tripBody(content, p)
    }
    content.addView(original)
    return ripple(if (trip != null) TicketView(this) else FrameLayout(this).apply {
        background = rounded(col(R.color.surface), dp(20).toFloat())
    }).apply {
        clipToOutline = trip == null
        addView(content, FrameLayout.LayoutParams(-1, -2))
        contentDescription = listOfNotNull(from, p.summary).joinToString(", ") + ". Tap to show the original text."
        setOnClickListener {
            if (onTap()) return@setOnClickListener
            val show = original.visibility != View.VISIBLE
            original.visibility = if (show) View.VISIBLE else View.GONE
            hint.text = if (show) "Hide text" else "Show text"
        }
    }
}

private fun Context.big(s: String, sp: Float, color: Int = col(R.color.text)) = label(s, sp, color, bold = true, lines = 1).apply {
    letterSpacing = -0.02f
    fontFeatureSettings = "tnum"
}

/** Small facts under the headline; tap one that can be copied. */
private fun Context.facts(into: LinearLayout, items: List<Pair<String, String>>) {
    if (items.isEmpty()) return
    items.chunked(if (items.size == 4) 2 else 3).forEach { rowItems ->
        into.addView(LinearLayout(this).apply {
            setPadding(0, dp(14), 0, 0)
            rowItems.forEach { (k, v) ->
                addView(vbox().apply {
                    addView(label(k, 11f, col(R.color.subtext)))
                    addView(label(v, 14f, bold = true, lines = 1).apply { fontFeatureSettings = "tnum" })
                    if (k in COPYABLE) {
                        contentDescription = "$k $v. Tap to copy."
                        setOnClickListener { copy(k, v) }
                    }
                }, LinearLayout.LayoutParams(0, -2, if (v.length > 12) 1.5f else 1f).apply { rightMargin = dp(8) })
            }
        })
    }
}

private val COPYABLE = setOf("PNR", "Tracking", "Reference")

private fun Context.tag(s: String, color: Int) = label(s, 12f, color, bold = true).apply {
    setPadding(dp(10), dp(5), dp(10), dp(5))
    background = rounded(soft(color), dp(12).toFloat())
}

private fun Context.otpBody(into: LinearLayout, p: Parsed.Otp, date: Long, tint: Int) {
    // Texts rarely say how long a code lasts; after an hour it is safe to call it old.
    val expired = System.currentTimeMillis() - date > (p.validMinutes ?: 60) * 60_000L
    val color = if (expired) col(R.color.subtext) else tint
    into.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, 0)
        val tileGap = if (p.code.length > 6) 3 else 5
        p.code.forEach { ch ->
            addView(TextView(this@otpBody).apply {
                text = "$ch"
                textSize = if (p.code.length > 6) 19f else 23f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(color)
                background = rounded(soft(color, 0x1C), dp(9).toFloat())
            }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(tileGap) })
        }
        addView(pill("Copy", if (expired) col(R.color.chip) else col(R.color.accent), if (expired) col(R.color.text) else col(R.color.onAccent)) { copy("Code", p.code) }
            .apply { setPadding(dp(16), dp(11), dp(16), dp(11)); contentDescription = "Copy code" },
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(7) })
    })
    val note = listOfNotNull(p.purpose, if (expired) "Expired" else p.validMinutes?.let {
        if (it >= 60 && it % 60 == 0) "Valid for ${it / 60} hr" else "Valid for $it min" }).joinToString(" · ")
    if (note.isNotEmpty()) into.addView(label(note, 13f, col(R.color.subtext), lines = 1).apply { setPadding(0, dp(10), 0, 0) })
}

private fun Context.moneyBody(into: LinearLayout, p: Parsed.Money) {
    val color = if (p.failed) col(R.color.subtext) else if (p.credit) col(R.color.money) else col(R.color.text)
    into.addView(big((if (p.failed) "" else if (p.credit) "+ " else "− ") + rupees(p.paise), 30f, color).apply {
        if (p.failed) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        setPadding(0, dp(10), 0, 0)
    })
    p.party?.let { into.addView(label((if (p.credit) "from " else "to ") + it, 15f, lines = 1)) }
    facts(into, listOfNotNull(p.mode?.let { "Paid by" to it }.takeIf { !p.credit } ?: p.mode?.let { "Via" to it },
        p.account?.let { "Account" to "•• $it" }, p.balancePaise?.let { "Balance" to rupees(it) }))
}

private fun Context.billBody(into: LinearLayout, p: Parsed.Bill, tint: Int) {
    into.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(10), 0, 0)
        addView(big(p.paise?.let { rupees(it) } ?: p.title, if (p.paise == null) 20f else 30f), LinearLayout.LayoutParams(0, -2, 1f))
        if (p.paid) addView(tag("Paid", col(R.color.money))) else p.due?.let { addView(tag("Due $it", tint)) }
    })
    p.minPaise?.let { into.addView(label("Minimum ${rupees(it)}", 14f, col(R.color.subtext))) }
}

private fun Context.orderBody(into: LinearLayout, p: Parsed.Order, tint: Int) {
    into.addView(big(p.status, 21f, if (p.step == null) col(R.color.danger) else col(R.color.text)).apply { setPadding(0, dp(10), 0, 0) })
    p.item?.let { into.addView(label(it, 14f, col(R.color.subtext), lines = 1)) }
    p.step?.let { step ->
        into.addView(LinearLayout(this).apply { // ordered, shipped, out for delivery, delivered
            setPadding(0, dp(12), 0, 0)
            for (i in 0..3) addView(View(this@orderBody).apply { background = rounded(if (i <= step) tint else col(R.color.chip), dp(3).toFloat()) },
                LinearLayout.LayoutParams(0, dp(6), 1f).apply { if (i < 3) rightMargin = dp(5) })
        })
    }
    facts(into, listOfNotNull(p.eta?.let { "Expected" to it.replaceFirstChar(Char::uppercase) }, p.id?.let { "Tracking" to it }))
}

private fun Context.tripBody(into: LinearLayout, p: Parsed.Trip) {
    if (p.from != null && p.to != null) into.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(12), 0, dp(2))
        val sp = if (maxOf(p.from.length, p.to.length) > 6) 19f else 28f
        addView(big(p.from, sp))
        addView(View(this@tripBody).apply { setBackgroundColor(col(R.color.divider)) }, LinearLayout.LayoutParams(0, dp(2), 1f).apply { leftMargin = dp(12) })
        addView(icon(p.icon(), col(R.color.travel)), LinearLayout.LayoutParams(dp(36), dp(28)))
        addView(View(this@tripBody).apply { setBackgroundColor(col(R.color.divider)) }, LinearLayout.LayoutParams(0, dp(2), 1f).apply { rightMargin = dp(12) })
        addView(big(p.to, sp))
    })
    into.addView(View(this).apply { tag = TicketView.TEAR }, LinearLayout.LayoutParams(-1, dp(18)))
    facts(into, listOfNotNull(p.date?.let { "Date" to it }, p.time?.let { "Departs" to it }, p.seat?.let { "Seat" to it }, "PNR" to p.pnr))
}

/** A card with a notch punched in each side and a dashed tear line between them, like a paper ticket. */
private class TicketView(ctx: Context) : FrameLayout(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.col(R.color.surface) }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ctx.col(R.color.divider)
        style = Paint.Style.STROKE
        strokeWidth = ctx.dp(2).toFloat()
        pathEffect = DashPathEffect(floatArrayOf(ctx.dp(5).toFloat(), ctx.dp(5).toFloat()), 0f)
    }
    private val shape = Path()

    init { setWillNotDraw(false) }

    override fun onDraw(c: Canvas) {
        val r = context.dp(20).toFloat()
        val notch = context.dp(9).toFloat()
        val tear = findViewWithTag<View>(TEAR)
        val y = tear.top + tear.height / 2f + (tear.parent as View).top
        val w = width.toFloat()
        shape.reset()
        shape.addRoundRect(0f, 0f, w, height.toFloat(), r, r, Path.Direction.CW)
        shape.op(Path().apply { addCircle(0f, y, notch, Path.Direction.CW); addCircle(w, y, notch, Path.Direction.CW) }, Path.Op.DIFFERENCE)
        c.drawPath(shape, fill)
        c.drawLine(notch + context.dp(8), y, w - notch - context.dp(8), y, dash)
    }

    companion object { const val TEAR = "tear" }
}

private fun Context.copy(what: String, text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(what, text).apply {
        // Android 13+ hides sensitive clips from its on-screen preview.
        if (what == "Code") description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    })
    Toast.makeText(this, "$what copied", Toast.LENGTH_SHORT).show()
}
