package com.smscleaner

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Cleanup: received texts grouped by junk confidence, then sender; 90%+ pre-ticked; nothing is deleted until you confirm. */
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
        val tabs = TabBar(this, Tab.CLEANUP)
        setScreen(vbox().apply {
            addView(topBar("Clean up", big = true))
            addView(ScrollView(this@CleanupActivity).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(goButton, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(8), dp(16), dp(6)) })
            addView(tabs.view)
        }, hideWhenTyping = tabs.view)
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

    /** Draws a fresh scan. Runs on app start and after every relearn, so the 90%+ groups are ticked again each time. */
    private fun render(scan: Brain.Scan) {
        shown = scan
        list.removeAllViews(); selected.clear(); bucketed.clear(); byId.clear()
        scan.scored.forEach { byId[it.first.id] = it.first }
        val sub = col(R.color.subtext)
        val bucket = scan.scored.filter { it.first.id in scan.flagged }
        bucket.forEach { bucketed += it.first.id; selected += it.first.id }
        val bucketSenders = bucket.map { groupKey(it.first.sender) }.toSet().size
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
                addView(label("Nothing is 90%+ likely junk right now. $learned", 14f, sub).apply { setPadding(0, dp(6), 0, 0) })
            }
            else -> card(col(R.color.junkTint)).apply {
                addView(label("${bucket.size} text${if (bucket.size == 1) " is" else "s are"} 90%+ likely junk", 22f, bold = true))
                addView(label("from $bucketSenders sender${if (bucketSenders == 1) "" else "s"} · all ticked", 15f)
                    .apply { setPadding(0, dp(2), 0, dp(8)) })
                addView(label("Texts are grouped by how sure the app is. Untick a group, a sender or a single text to keep it. " +
                    "Nothing is deleted until you confirm.", 14f, sub))
                addView(label(learned, 12f, sub).apply { setPadding(0, dp(6), 0, 0) })
            }
        }, cardLp())

        val byTier = scan.scored.groupBy { confidenceTier(it.second) }
        for (tier in 0..CONFIDENCE_TIERS.size) byTier[tier]?.let { addTier(tier, it, scan.trained) }
        addBackupCard()
        updateCount()
    }

    /** Export/Import: uninstalling erases what the app learned, so let the user keep it in a file of their own. */
    private fun addBackupCard() {
        list.addView(card().apply {
            addView(label("💾  Keep what it learned", 16f, bold = true))
            addView(label("Uninstalling the app erases what it learned. Export saves it to a file you choose; " +
                "Import brings it back after a reinstall.", 13f, col(R.color.subtext)).apply { setPadding(0, dp(4), 0, dp(10)) })
            addView(LinearLayout(this@CleanupActivity).apply {
                addView(pill("Export", col(R.color.accent), col(R.color.onAccent)) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "sms-cleaner-learning.txt"), EXPORT)
                })
                addView(pill("Import", col(R.color.chip), col(R.color.text)) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*"), IMPORT)
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            })
        }, cardLp().apply { topMargin = dp(18) })
    }

    private fun exportTo(uri: Uri) = Thread {
        val ok = runCatching {
            val text = Brain.exportLearning(this)
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
        }.isSuccess
        runOnUiThread { toast(if (ok) "Saved what it learned." else "Couldn't save the file.") }
    }.start()

    private fun importFrom(uri: Uri) = Thread {
        val ok = runCatching {
            val text = contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            Brain.importLearning(this, text)
        }.getOrDefault(false)
        if (!ok) return@Thread runOnUiThread { toast("That isn't an SMS Cleaner learning file.") }
        val s = Brain.scan(this)
        runOnUiThread { toast("Restored what it learned."); render(s) }
    }.start()

    /** One confidence group ("99%+", "90%+", ...): a heading with a tick box for the whole group, then its senders. */
    private fun addTier(tier: Int, items: List<Pair<Sms, Double>>, trained: Boolean) {
        val sub = col(R.color.subtext)
        val under50 = tier >= CONFIDENCE_TIERS.size
        val groups = items.groupBy { groupKey(it.first.sender) }.values.sortedByDescending { it.size }
        val ids = items.map { it.first.id }
        val title = when {
            !trained -> "Not scored yet"
            under50 -> "$UNDER_50_LABEL · probably not junk"
            else -> "${tierLabel(tier)} likely junk"
        }
        val counts = "${items.size} text${if (items.size == 1) "" else "s"} from ${groups.size} sender${if (groups.size == 1) "" else "s"}"
        val refreshers = ArrayList<() -> Unit>()
        // No select-all for the "probably not junk" group: one tap there could tick a whole inbox of real texts.
        val tierBox = if (under50) null else checkBox(ids.all { it in selected }).apply {
            contentDescription = "Select all $title"
            setOnClickListener {
                val on = isChecked
                ids.forEach { if (on) selected += it else selected -= it }
                refreshers.forEach { it() }
                updateCount()
            }
        }
        list.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(16), dp(4))
            addView(vbox().apply {
                addView(label(title, 15f, bold = true))
                addView(label(counts, 13f, sub))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            tierBox?.let { addView(it) }
        })
        val syncTierBox = { tierBox?.isChecked = ids.all { it in selected }; Unit }
        groups.forEach { refreshers += addGroup(it, showPct = trained, onChange = syncTierBox) }
    }

    /**
     * One card per sender: name, its sender IDs, count, preview, a tick box for the whole group; tap to see texts.
     * Returns a function that redraws its tick boxes from [selected] (used by the confidence group's select-all).
     */
    private fun addGroup(items: List<Pair<Sms, Double>>, showPct: Boolean, onChange: () -> Unit): () -> Unit {
        val sub = col(R.color.subtext)
        val first = items.first().first.sender
        val business = first.any { it.isLetter() }
        val title = if (business) brandName(first) else Brain.name(this, first)
        val ids = items.map { it.first.sender }.distinct()
        val senderIds = (if (business || title != first) ids.take(3).joinToString(", ") + if (ids.size > 3) " +${ids.size - 3}" else "" else null)
        val stats = "${items.size} text${if (items.size == 1) "" else "s"}" +
            if (showPct) " · up to ${(items.maxOf { it.second } * 100).toInt()}% junk" else ""

        val chevron = label("▾", 18f, sub).apply { setPadding(dp(8), 0, dp(4), 0) }
        val groupBox = checkBox(items.all { it.first.id in selected }).apply { contentDescription = "Select all from $title" }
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
                    onChange()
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
            onChange()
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
        return {
            groupBox.isChecked = items.all { it.first.id in selected }
            boxes.forEachIndexed { i, b -> b.isChecked = items[i].first.id in selected }
        }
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
        val uri = data?.data
        if (requestCode == EXPORT) { if (resultCode == RESULT_OK && uri != null) exportTo(uri); return }
        if (requestCode == IMPORT) { if (resultCode == RESULT_OK && uri != null) importFrom(uri); return }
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
        private const val EXPORT = 3
        private const val IMPORT = 4
        const val MAX_ROWS = 300 // texts drawn per opened group; the rest still follow the group's tick box
    }
}
