package com.smscleaner

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.os.Bundle
import android.provider.Telephony
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Cleanup: every received text grouped by sender; likely junk pre-ticked; nothing is deleted until you confirm. */
class CleanupActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var goButton: TextView
    private val selected = HashSet<Long>()   // ticked text ids (groups load their rows lazily)
    private val bucketed = HashSet<Long>()   // ids the model flagged as junk
    private val byId = HashMap<Long, Sms>()
    private var shown: Brain.Scan? = null
    private var awaitingRole = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = vbox().apply { setPadding(0, dp(4), 0, dp(12)) }
        goButton = pill("Nothing selected", col(R.color.danger), col(R.color.onDanger)) { onGo() }
        setScreen(vbox().apply {
            addView(topBar("Clean up", subtitle = "Texts grouped by sender", back = true))
            addView(ScrollView(this@CleanupActivity).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(goButton, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(8), dp(16), dp(12)) })
        })
    }

    override fun onResume() {
        super.onResume()
        if (awaitingRole) return // keep the user's ticks while the default-SMS dialog is up
        val cached = Brain.cachedScan()
        if (cached != null) { if (cached !== shown) render(cached); return } // nothing changed: no reload
        if (shown == null) {
            list.removeAllViews()
            list.addView(label("Looking for junk…", 15f, col(R.color.subtext)).apply { setPadding(dp(20), dp(24), dp(20), 0) })
            updateCount()
        }
        Thread { val s = Brain.scan(this); runOnUiThread { render(s) } }.start()
    }

    private fun render(scan: Brain.Scan) {
        shown = scan
        list.removeAllViews(); selected.clear(); bucketed.clear(); byId.clear()
        scan.scored.forEach { byId[it.first.id] = it.first }
        val sub = col(R.color.subtext)
        val (bucket, rest) = scan.scored.partition { it.first.id in scan.flagged }
        val junkGroups = bucket.groupBy { groupKey(it.first.sender) }.values.sortedByDescending { it.size }
        val otherGroups = rest.groupBy { groupKey(it.first.sender) }.values.sortedByDescending { it.size }
        bucket.forEach { bucketed += it.first.id; selected += it.first.id }
        val d = scan.docs
        val learned = "Learned from ${d["junk"]} deleted and ${d["keep"]} kept texts."

        list.addView(when {
            !scan.trained -> card().apply {
                addView(label("🌱  Still learning", 18f, bold = true))
                addView(label((if (d["junk"] == 0) "Delete a few spam texts (tick them below, or long-press in a chat). "
                    else "It needs a few texts you want to keep: reply to a conversation or save the sender as a contact. ") +
                    "Then it starts grouping junk for you.", 14f, sub).apply { setPadding(0, dp(6), 0, dp(6)) })
                addView(label(learned, 12f, sub))
            }
            bucket.isEmpty() -> card().apply {
                addView(label("✨  All clean", 18f, bold = true))
                addView(label("No likely junk right now. $learned", 14f, sub).apply { setPadding(0, dp(6), 0, 0) })
            }
            else -> card(col(R.color.junkTint)).apply {
                addView(label("${bucket.size} likely junk text${if (bucket.size == 1) "" else "s"}", 22f, bold = true))
                addView(label("from ${junkGroups.size} sender${if (junkGroups.size == 1) "" else "s"} · all ticked", 15f)
                    .apply { setPadding(0, dp(2), 0, dp(8)) })
                addView(label("Untick a sender or a single text to keep it. Nothing is deleted until you confirm.", 14f, sub))
                addView(label(learned, 12f, sub).apply { setPadding(0, dp(6), 0, 0) })
            }
        }, cardLp())

        junkGroups.forEach { addGroup(it, junk = true) }
        if (otherGroups.isNotEmpty()) {
            list.addView(label("Not flagged · ${rest.size} texts from ${otherGroups.size} senders", 14f, sub, bold = true)
                .apply { setPadding(dp(20), dp(18), dp(20), dp(4)) })
            otherGroups.forEach { addGroup(it, junk = false) }
        }
        updateCount()
    }

    /** One card per sender: name, its sender IDs, count, preview, a tick box for the whole group; tap to see texts. */
    private fun addGroup(items: List<Pair<Sms, Double>>, junk: Boolean) {
        val sub = col(R.color.subtext)
        val first = items.first().first.sender
        val business = first.any { it.isLetter() }
        val title = if (business) groupKey(first).uppercase() else Brain.name(this, first)
        val ids = items.map { it.first.sender }.distinct()
        val senderIds = (if (business || title != first) ids.take(3).joinToString(", ") + if (ids.size > 3) " +${ids.size - 3}" else "" else null)
        val stats = "${items.size} text${if (items.size == 1) "" else "s"}" +
            if (junk) " · up to ${(items.maxOf { it.second } * 100).toInt()}% junk" else ""

        val chevron = label("▾", 18f, sub).apply { setPadding(dp(8), 0, dp(4), 0) }
        val groupBox = checkBox(junk).apply { contentDescription = "Select all from $title" }
        val children = vbox().apply { visibility = View.GONE; setPadding(0, dp(8), 0, 0) }
        val boxes = ArrayList<CheckBox>()

        fun buildChildren() {
            for ((m, p) in items.take(MAX_ROWS)) boxes += checkBox(m.id in selected).apply {
                text = "${m.body.take(200)}\n${m.sender} · ${(p * 100).toInt()}% junk"
                textSize = 14f
                setPadding(dp(8), dp(6), 0, dp(6))
                setOnCheckedChangeListener { _, on ->
                    if (on) selected += m.id else selected -= m.id
                    groupBox.isChecked = items.all { it.first.id in selected }
                    updateCount()
                }
            }.also { children.addView(it, LinearLayout.LayoutParams(-1, -2)) }
            if (items.size > MAX_ROWS) children.addView(label("…and ${items.size - MAX_ROWS} more, ticked together with the group",
                13f, sub).apply { setPadding(dp(8), dp(6), 0, 0) })
        }

        groupBox.setOnClickListener {
            val on = groupBox.isChecked
            items.forEach { if (on) selected += it.first.id else selected -= it.first.id }
            boxes.forEach { it.isChecked = on }
            updateCount()
        }
        val header = ripple(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(avatar(if (business) first else title, 40))
            addView(vbox().apply {
                setPadding(dp(12), 0, dp(4), 0)
                addView(label(title, 16f, bold = true, lines = 1))
                senderIds?.let { addView(label(it, 12f, sub, lines = 1)) }
                addView(label(stats, 13f, sub, lines = 1))
                addView(label("“${items.first().first.body.replace('\n', ' ')}”", 13f, sub, lines = 1).apply { setPadding(0, dp(2), 0, 0) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chevron)
            addView(groupBox)
            contentDescription = "$title, $stats. Tap to show texts."
            setOnClickListener {
                if (boxes.isEmpty()) buildChildren()
                val show = children.visibility != View.VISIBLE
                children.visibility = if (show) View.VISIBLE else View.GONE
                chevron.text = if (show) "▴" else "▾"
            }
        })
        list.addView(card().apply { addView(header); addView(children) }, cardLp())
    }

    private fun updateCount() {
        val n = selected.size
        goButton.text = if (n == 0) "Nothing selected" else "Delete $n selected"
        goButton.isEnabled = n > 0
        goButton.alpha = if (n > 0) 1f else 0.4f
    }

    private fun onGo() {
        val ticked = selected.mapNotNull { byId[it] }
        if (ticked.isEmpty()) return
        if (!Brain.isDefault(this)) {
            awaitingRole = true
            @Suppress("DEPRECATION")
            startActivityForResult(Brain.roleIntent(this), 2)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Delete ${ticked.size} text(s) from ${ticked.map { groupKey(it.sender) }.toSet().size} sender(s)?")
            .setMessage("They will be permanently deleted from this phone. This cannot be undone.")
            .setPositiveButton("Delete") { _, _ -> delete(ticked) }
            .setNegativeButton("Cancel", null).show()
    }

    @Deprecated("Activity API; fine for this single-screen flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 2) return
        awaitingRole = false
        if (Brain.isDefault(this)) onGo() else toast("Not deleted: SMS Cleaner isn't your messages app.")
    }

    private fun delete(ticked: List<Sms>) {
        goButton.isEnabled = false
        goButton.text = "Deleting…"
        val rescued = bucketed.filter { it !in selected }.mapNotNull { byId[it] }
        Thread {
            val gone = ticked.filter { contentResolver.delete(ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, it.id), null, null) > 0 }
            Brain.use(this) { it.applyDecision(gone, rescued) }
            val s = Brain.scan(this)
            runOnUiThread { toast("Deleted ${gone.size} of ${ticked.size}."); render(s) }
        }.start()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        const val MAX_ROWS = 300 // texts drawn per opened group; the rest still follow the group's tick box
    }
}
