package com.smscleaner

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Telephony
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import java.util.Calendar

/** Codes, payments, bills, orders and trips from every chat in one place, newest first. */
class HighlightsActivity : Activity() {
    private class Item(val address: String, val body: String, val date: Long, val parsed: Parsed)

    private enum class Show(val title: String, val none: String) {
        ALL("All", "Codes, payments, bills, orders and trips from your texts will show up here."),
        OTP("Codes", "No one-time codes in the last six months."),
        MONEY("Money", "No payments in the last six months."),
        BILL("Bills", "No bills in the last six months."),
        ORDER("Orders", "No orders in the last six months."),
        TRIP("Travel", "No trips in the last six months.");

        fun has(p: Parsed) = when (this) {
            ALL -> true
            OTP -> p is Parsed.Otp
            MONEY -> p is Parsed.Money
            BILL -> p is Parsed.Bill
            ORDER -> p is Parsed.Order
            TRIP -> p is Parsed.Trip
        }
    }

    private lateinit var list: ListView
    private lateinit var chips: ChipRow
    private lateinit var tabs: TabBar
    private var items: List<Item>? = null // null while loading
    private var show = Show.ALL
    private var rows: List<() -> View> = emptyList() // built only when scrolled into view
    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int) = i
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View = rows[i]()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tabs = TabBar(this, Tab.HIGHLIGHTS)
        chips = ChipRow(this) { show = Show.values()[it]; render(); list.setSelection(0) }
        list = ListView(this).apply {
            divider = null
            setSelector(android.R.color.transparent)
            setPadding(0, dp(6), 0, dp(12))
            clipToPadding = false
            adapter = this@HighlightsActivity.adapter
        }
        setScreen(vbox().apply {
            addView(topBar("Highlights", big = true))
            addView(chips.view)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(tabs.view)
        }, hideWhenTyping = tabs.view)
        render()
    }

    override fun onResume() {
        super.onResume()
        Brain.cachedScan()?.let { tabs.setJunk(it.bucket) }
        if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) { items = emptyList(); return render() }
        Thread {
            val loaded = load()
            runOnUiThread { if (loaded.map { it.date } != items?.map { it.date }) { items = loaded; render() } } // unchanged: keep the scroll position
        }.start()
    }

    /** Whole months only, so the oldest month's totals are complete. */
    private fun load(): List<Item> {
        val since = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.MONTH, -5)
        }.timeInMillis
        val out = ArrayList<Item>()
        contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf("_id", "address", "body", "date"), "date >= ?", arrayOf("$since"), "date DESC")?.use { c ->
            while (c.moveToNext()) {
                val address = c.getString(1) ?: continue
                val body = c.getString(2) ?: continue
                Brain.parsed(c.getLong(0), address, body)?.let { out += Item(address, body, c.getLong(3), it) }
            }
        }
        out.distinctBy { it.address }.forEach { Brain.name(this, it.address) } // warm the contact-name cache off the main thread
        return out
    }

    private fun render() {
        chips.show(Show.values().map { it.title }, show.ordinal)
        val all = items
        val shown = all.orEmpty().filter { show.has(it.parsed) }
        rows = buildList {
            if (all == null) add { note("Reading your texts…") }
            else if (shown.isEmpty()) add { note(show.none) }
            // Money totals: this month up top, and one per month in the Money list.
            val months = all.orEmpty().filter { it.parsed is Parsed.Money }.groupBy { month(it.date) }
            var last = ""
            if (show == Show.ALL) months[month(System.currentTimeMillis())]?.let { add { totals(month(System.currentTimeMillis()), it) } }
            for (item in shown) {
                val head = if (show == Show.MONEY) month(item.date) else day(item.date)
                if (head != last) {
                    last = head
                    if (show == Show.MONEY) add { totals(head, months.getValue(head)) }
                    else add { label(head, 13f, col(R.color.subtext), bold = true).apply { setPadding(dp(24), dp(16), dp(24), dp(4)) } }
                }
                add {
                    padded(smartCard(item.parsed, item.body, item.date, time(item.date), Brain.name(this@HighlightsActivity, item.address),
                        onOpenChat = { startActivity(ThreadActivity.intent(this@HighlightsActivity, item.address)) }))
                }
            }
        }
        adapter.notifyDataSetChanged()
    }

    /** The day is already in the heading, except in the Money list, which is grouped by month. */
    private fun time(date: Long) = DateUtils.formatDateTime(this, date, DateUtils.FORMAT_SHOW_TIME or
        if (show == Show.MONEY) DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_MONTH else 0)

    private fun padded(v: View) = FrameLayout(this).apply { setPadding(dp(16), dp(6), dp(16), dp(6)); addView(v, FrameLayout.LayoutParams(-1, -2)) }

    private fun note(s: String) = label(s, 15f, col(R.color.subtext)).apply { setPadding(dp(24), dp(24), dp(24), 0) }

    private fun month(date: Long) = DateUtils.formatDateTime(this, date, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY)

    private fun day(date: Long) = DateUtils.getRelativeTimeSpanString(date, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL).toString()

    /** Blue panel: spent and received in one month, as far as the texts say. */
    private fun totals(title: String, items: List<Item>): View {
        val money = items.mapNotNull { it.parsed as? Parsed.Money }
        val (out, inn) = moneyTotals(money)
        val on = col(R.color.onAccent)
        val soft = (on and 0x00FFFFFF) or (0xD0 shl 24)
        fun column(k: String, v: Long) = vbox().apply {
            addView(label(k, 13f, soft))
            addView(label(rupees(v / 100 * 100), 26f, on, bold = true, lines = 1).apply {
                letterSpacing = -0.02f
                setAutoSizeTextTypeUniformWithConfiguration(14, 26, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }, LinearLayout.LayoutParams(-1, dp(36)))
        }
        return padded(card(col(R.color.accent)).apply {
            addView(label(title, 15f, on, bold = true).apply { setPadding(0, 0, 0, dp(12)) })
            addView(LinearLayout(this@HighlightsActivity).apply {
                addView(column("Spent", out), LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(12) })
                addView(column("Received", inn), LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(label("Added up from ${money.size} bank text${if (money.size == 1) "" else "s"}", 12f, soft).apply { setPadding(0, dp(8), 0, 0) })
        })
    }
}
