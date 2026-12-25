package com.smscleaner

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/** One conversation: chat bubbles grouped by day, compose bar, long-press a text to delete it. */
class ThreadActivity : Activity() {
    private data class Msg(val id: Long, val type: Int, val body: String, val date: Long, val parsed: Parsed?)

    private lateinit var address: String
    private var threadId = 0L
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var normalTop: View
    private lateinit var selBar: SelectionBar
    private val picked = LinkedHashSet<Long>()   // selected text ids
    private val rows = HashMap<Long, View>()
    private var shown: List<Msg> = emptyList()
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Opened from our own screens/notifications (extra) or from other apps via sms:/smsto: links (data).
        address = intent.getStringExtra(EXTRA_ADDRESS)
            ?: intent.data?.schemeSpecificPart?.substringBefore('?')?.takeIf { it.isNotBlank() }
            ?: return finish()
        threadId = Telephony.Threads.getOrCreateThreadId(this, address)
        val name = Brain.name(this, address)

        list = vbox().apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }
        scroll = ScrollView(this).apply { addView(list) }
        input = EditText(this).apply {
            setText(intent.getStringExtra("sms_body") ?: "")
            textSize = 16f
            maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.subtext))
            background = rounded(col(R.color.surface), dp(22).toFloat())
            minHeight = dp(44)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val send = iconButton(R.drawable.ic_send, col(R.color.onAccent), "Send", col(R.color.accent)) { send() }
        normalTop = topBar(name, subtitle = address.takeIf { it != name }, back = true, leading = avatar(name, 40))
        selBar = SelectionBar(this, onClose = { picked.clear(); paintPicked() },
            onAll = { shown.forEach { picked += it.id }; paintPicked() }, onDelete = { confirmDeletePicked() })
        setScreen(vbox().apply {
            addView(normalTop)
            addView(selBar.view, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(12), dp(12), dp(8)) })
            addView(View(this@ThreadActivity).apply { setBackgroundColor(col(R.color.divider)) }, LinearLayout.LayoutParams(-1, 1))
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(LinearLayout(this@ThreadActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(12))
                addView(input, LinearLayout.LayoutParams(0, -2, 1f))
                addView(send, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(10) })
            })
        })
    }

    override fun onResume() {
        super.onResume()
        contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
        Notifier.cancel(this, threadId)
        // Re-checked each time, so the hint updates right after the app is made the default.
        input.hint = if (Brain.isDefault(this)) "Text message" else "Set SMS Cleaner as your messages app to send"
        refresh()
    }

    override fun onPause() {
        super.onPause()
        contentResolver.unregisterContentObserver(observer)
    }

    private var loadNo = 0

    /** Reads and parses off the main thread; only the latest load gets drawn. */
    private fun refresh() {
        val no = ++loadNo
        Thread {
            val msgs = load()
            runOnUiThread { if (no == loadNo && !isDestroyed) show(msgs) }
        }.start()
    }

    private fun load(): List<Msg> {
        val msgs = ArrayList<Msg>()
        var unread = false
        contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("_id", "type", "body", "date", "read"),
            "thread_id = ?", arrayOf("$threadId"), "date DESC")?.use { c ->
            while (msgs.size < 500 && c.moveToNext()) {
                val body = c.getString(2) ?: ""
                val received = c.getInt(1) == Telephony.Sms.MESSAGE_TYPE_INBOX
                msgs += Msg(c.getLong(0), c.getInt(1), body, c.getLong(3),
                    if (received) Brain.parsed(c.getLong(0), address, body) else null)
                if (c.getInt(4) == 0) unread = true
            }
        }
        // Only update when needed: the update fires our own observer, which calls refresh again.
        if (unread && Brain.isDefault(this)) contentResolver.update(Telephony.Sms.CONTENT_URI,
            ContentValues().apply { put(Telephony.Sms.READ, 1); put(Telephony.Sms.SEEN, 1) },
            "thread_id = ? AND read = 0", arrayOf("$threadId"))
        return msgs
    }

    private fun show(msgs: List<Msg>) {
        list.removeAllViews()
        rows.clear()
        shown = msgs
        picked.retainAll(msgs.mapTo(HashSet()) { it.id })
        if (msgs.isEmpty()) list.addView(label("No messages yet. Say hi 👋", 14f, col(R.color.subtext)).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(40), 0, 0)
        }, LinearLayout.LayoutParams(-1, -2))
        var lastDay = ""
        for (m in msgs.asReversed()) {
            val day = DateUtils.formatDateTime(this, m.date,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
            if (day != lastDay) {
                lastDay = day
                list.addView(label(day, 12f, col(R.color.subtext), bold = true).apply {
                    gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(6))
                }, LinearLayout.LayoutParams(-1, -2))
            }
            list.addView((if (m.parsed != null) smart(m, m.parsed) else bubble(m)).also { rows[m.id] = it })
        }
        paintPicked()
        if (picked.isEmpty()) scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    /** A text the app understood: a neat card, with the original wording one tap away. */
    private fun smart(m: Msg, p: Parsed) = vbox().apply {
        setPadding(0, dp(5), dp(28), dp(5))
        addView(smartCard(p, m.body, m.date, DateUtils.formatDateTime(this@ThreadActivity, m.date, DateUtils.FORMAT_SHOW_TIME), null,
             onTap = { if (picked.isNotEmpty()) { toggle(m.id); true } else false }).apply {
            setOnLongClickListener { toggle(m.id); true }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun bubble(m: Msg) = vbox().apply {
        val mine = m.type != Telephony.Sms.MESSAGE_TYPE_INBOX
        val big = dp(20).toFloat()
        val tail = dp(6).toFloat()
        gravity = if (mine) Gravity.END else Gravity.START
        setPadding(0, dp(3), 0, dp(3))
        addView(label(m.body, 16f, if (mine) col(R.color.onAccent) else col(R.color.text)).apply {
            maxWidth = (resources.displayMetrics.widthPixels * 0.78).toInt()
            setPadding(dp(16), dp(11), dp(16), dp(11))
            setLineSpacing(0f, 1.1f)
            background = GradientDrawable().apply {
                setColor(if (mine) col(R.color.accent) else col(R.color.surface))
                // corners: top-left, top-right, bottom-right, bottom-left; the "tail" corner is sharper
                cornerRadii = if (mine) floatArrayOf(big, big, big, big, tail, tail, big, big)
                else floatArrayOf(big, big, big, big, big, big, tail, tail)
            }
            setOnLongClickListener { toggle(m.id); true } // long-press starts multi-select
            setOnClickListener { if (picked.isNotEmpty()) toggle(m.id) }
        })
        val time = DateUtils.formatDateTime(this@ThreadActivity, m.date, DateUtils.FORMAT_SHOW_TIME)
        val (status, color) = when (m.type) {
            Telephony.Sms.MESSAGE_TYPE_FAILED -> "  ·  Not sent" to col(R.color.danger)
            Telephony.Sms.MESSAGE_TYPE_OUTBOX, Telephony.Sms.MESSAGE_TYPE_QUEUED -> "  ·  Sending…" to col(R.color.subtext)
            else -> "" to col(R.color.subtext)
        }
        addView(label(time + status, 11f, color).apply { setPadding(dp(6), dp(2), dp(6), 0) })
    }

    private fun send() {
        val body = input.text.toString().trim()
        if (body.isEmpty()) return
        if (!Brain.isDefault(this)) return toast("Set SMS Cleaner as your messages app to send texts.")
        SmsSender.send(this, address, body)
        input.setText("")
    }

    private fun toggle(id: Long) {
        if (!picked.remove(id)) picked += id
        paintPicked()
    }

    private fun paintPicked() {
        for ((id, v) in rows) v.setBackgroundColor(if (id in picked) col(R.color.selected) else 0)
        selBar.show(picked.size)
        normalTop.visibility = if (picked.isEmpty()) View.VISIBLE else View.GONE
    }

    @Deprecated("Activity API; fine here")
    override fun onBackPressed() {
        if (picked.isNotEmpty()) { picked.clear(); paintPicked() } else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun confirmDeletePicked() {
        if (!Brain.isDefault(this)) return toast("Set SMS Cleaner as your messages app first.")
        val chosen = shown.filter { it.id in picked }
        val received = chosen.count { it.type == Telephony.Sms.MESSAGE_TYPE_INBOX }
        AlertDialog.Builder(this)
            .setTitle("Delete ${chosen.size} text${if (chosen.size == 1) "" else "s"}?")
            .setMessage("They are permanently deleted." +
                if (received > 0) " SMS Cleaner learns from the $received received one${if (received == 1) "" else "s"} as junk." else "")
            .setPositiveButton("Delete") { _, _ ->
                picked.clear(); paintPicked()
                Thread {
                    val gone = chosen.filter { contentResolver.delete(ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, it.id), null, null) > 0 }
                    val learn = gone.filter { it.type == Telephony.Sms.MESSAGE_TYPE_INBOX }.map { Sms(it.id, address, it.body) }
                    Brain.use(this) { it.applyDecision(learn, emptyList()) }
                    Brain.scan(this) // re-score junk groups right away with what it just learned
                    runOnUiThread { toast("Deleted ${gone.size}. Learned from ${learn.size} received texts.") }
                }.start()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        private const val EXTRA_ADDRESS = "address"
        fun intent(ctx: Context, address: String): Intent =
            Intent(ctx, ThreadActivity::class.java).putExtra(EXTRA_ADDRESS, address)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}
