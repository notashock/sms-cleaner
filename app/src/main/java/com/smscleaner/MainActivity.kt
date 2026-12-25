package com.smscleaner

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.graphics.Typeface
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/** Home screen: conversations with search and filters, plus a card for setup. */
class MainActivity : Activity() {
    data class Convo(val threadId: Long, val address: String, val snippet: String, val date: Long, var unread: Int) {
        val parsed = SmsParser.parse(address, snippet) // read once, off the main thread
    }

    private lateinit var list: LinearLayout
    private lateinit var normalTop: View
    private lateinit var tabs: TabBar
    private lateinit var chips: ChipRow
    private var filter = ChatFilter.ALL
    private lateinit var selBar: SelectionBar
    private val picked = LinkedHashSet<Long>()        // selected thread ids
    private val rowViews = HashMap<Long, View>()
    private val pickedTexts = LinkedHashSet<Long>()   // selected single texts (search results)
    private val textRows = HashMap<Long, View>()
    private var visibleChats: List<Long> = emptyList()      // thread ids the current filter shows
    private var searchPeople: List<Long> = emptyList()      // thread ids of conversations matching the search
    private var searchHits: List<Brain.Hit> = emptyList()   // texts matching the search
    @Volatile private var lastBucket = 0
    private var convos: Collection<Convo> = emptyList()
    private var smsDirty = true
    private var resumed = false
    private var isDefault = false // last known "are we the default SMS app"; re-checked on every return to this screen
    private var query = ""
    private val ui = Handler(Looper.getMainLooper())
    private val debouncedRefresh = Runnable { refresh() }
    private val runSearch = Runnable { search() }
    private val observer = object : ContentObserver(ui) {
        override fun onChange(selfChange: Boolean) {
            smsDirty = true
            ui.removeCallbacks(debouncedRefresh)
            if (resumed) ui.postDelayed(debouncedRefresh, 400) // one reload per burst; when hidden, reload on return
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = vbox().apply { setPadding(0, 0, 0, dp(96)) } // room for the floating button
        // Round floating compose button, bottom right.
        val fab = iconButton(R.drawable.ic_compose, col(R.color.onAccent), "Start chat", col(R.color.accent), 58) { askNumber() }
            .apply { elevation = dp(6).toFloat() }
        normalTop = topBar("Messages", big = true)
        tabs = TabBar(this, Tab.CHATS)
        chips = ChipRow(this) { filter = ChatFilter.values()[it]; render(convos, lastBucket) }
        selBar = SelectionBar(this, onClose = { clearPicked() }, onAll = { selectAll() }, onDelete = { confirmDeletePicked() })
        setScreen(FrameLayout(this).apply {
            addView(vbox().apply {
                addView(normalTop)
                addView(selBar.view, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(12), dp(12), dp(8)) })
                addView(EditText(this@MainActivity).apply {
                    hint = "Search"
                    textSize = 16f
                    isSingleLine = true
                    setTextColor(col(R.color.text))
                    setHintTextColor(col(R.color.subtext))
                    background = rounded(col(R.color.surface), dp(22).toFloat())
                    setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
                    compoundDrawableTintList = android.content.res.ColorStateList.valueOf(col(R.color.subtext))
                    compoundDrawablePadding = dp(10)
                    minHeight = dp(44)
                    setPadding(dp(14), dp(8), dp(16), dp(8))
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                        override fun afterTextChanged(e: Editable?) {
                            query = e.toString().trim()
                            ui.removeCallbacks(runSearch)
                            chips.view.visibility = if (query.isEmpty()) View.VISIBLE else View.GONE
                            if (query.isEmpty()) render(convos, lastBucket) else ui.postDelayed(runSearch, 250)
                        }
                    })
                }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), 0, dp(16), dp(12)) })
                addView(chips.view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
                addView(ScrollView(this@MainActivity).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(tabs.view)
            })
            addView(fab, FrameLayout.LayoutParams(dp(58), dp(58), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(20), dp(20), dp(22), dp(96)) })
        }, hideWhenTyping = tabs.view)
        list.addView(label("Loading your messages…", 15f, col(R.color.subtext)).apply { setPadding(dp(20), dp(24), dp(20), 0) })
        contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)

        val want = mutableListOf(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS)
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Updater.onChange = { if (query.isEmpty()) render(convos, lastBucket) }
        Updater.onHomeOpened(this)
        // The user may have just made us the default app (role dialog or phone Settings): if that changed, redraw,
        // because the cached path below would otherwise keep showing the "Set as default" card.
        val nowDefault = Brain.isDefault(this)
        if (nowDefault != isDefault) { isDefault = nowDefault; smsDirty = true }
        if (smsDirty) return refresh()
        // Nothing changed while away: reuse the list; only the junk count may have moved (after a cleanup).
        val cached = Brain.cachedScan() ?: return refresh()
        if (cached.bucket != lastBucket) { lastBucket = cached.bucket; if (query.isEmpty()) render(convos, lastBucket) }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        Updater.onChange = null
    }

    override fun onDestroy() {
        super.onDestroy()
        contentResolver.unregisterContentObserver(observer)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = refresh()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != ROLE_REQUEST) return
        isDefault = Brain.isDefault(this)
        if (isDefault) {
            toast("SMS Cleaner is now your messages app.")
            // Android grants SMS access along with the role; ask for whatever is still missing.
            val missing = listOf(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        }
        smsDirty = true // onResume runs next and redraws
    }

    private fun refresh() {
        if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return render(emptyList(), 0)
        smsDirty = false
        Thread {
            val t0 = System.currentTimeMillis()
            val loaded = loadConvos()
            android.util.Log.i("SmsCleaner", "convos ${loaded.size} in ${System.currentTimeMillis() - t0} ms")
            runOnUiThread {
                val t1 = System.currentTimeMillis()
                convos = loaded; if (query.isEmpty()) render(loaded, lastBucket) // list first; learning after
                android.util.Log.i("SmsCleaner", "render in ${System.currentTimeMillis() - t1} ms")
            }
            val t2 = System.currentTimeMillis()
            lastBucket = Brain.scan(this).bucket
            android.util.Log.i("SmsCleaner", "scan in ${System.currentTimeMillis() - t2} ms")
            runOnUiThread { if (query.isEmpty()) render(convos, lastBucket) }
        }.start()
    }

    private fun search() {
        val q = query
        Thread {
            val hits = Brain.search(this, q)
            runOnUiThread { if (q == query) renderSearch(q, hits) }
        }.start()
    }

    private fun renderSearch(q: String, hits: List<Brain.Hit>) {
        list.removeAllViews()
        rowViews.clear(); textRows.clear()
        val sub = col(R.color.subtext)
        val people = convos.filter { Brain.name(this, it.address).contains(q, true) || it.address.contains(q, true) }
        searchPeople = people.map { it.threadId }
        searchHits = hits
        picked.retainAll(searchPeople.toSet())             // only what's on screen stays selected
        pickedTexts.retainAll(hits.mapTo(HashSet()) { it.id })
        if (people.isNotEmpty()) {
            list.addView(label("Conversations · ${people.size}", 13f, sub, bold = true).apply { setPadding(dp(20), dp(8), dp(20), dp(4)) })
            people.forEach { c -> list.addView(convoRow(c).also { rowViews[c.threadId] = it }) }
        }
        list.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(12), dp(4))
            val more = if (hits.size >= Brain.SEARCH_LIMIT) "+" else ""
            addView(label(if (hits.isEmpty()) "No messages contain “$q”" else "Messages · ${hits.size}$more", 13f, sub, bold = true),
                LinearLayout.LayoutParams(0, -2, 1f))
            if (hits.isNotEmpty() || people.isNotEmpty()) addView(ripple(label("Select all ${people.size + hits.size}", 13f,
                col(R.color.accent), bold = true).apply {
                setPadding(dp(8), dp(6), dp(8), dp(6))
                contentDescription = "Select all search results"
                setOnClickListener { selectAll() }
            }))
        })
        for (h in hits.take(MAX_HIT_ROWS)) list.addView(ripple(LinearLayout(this).apply {
            val name = Brain.name(this@MainActivity, h.address)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(avatar(name, 40))
            addView(vbox().apply {
                setPadding(dp(14), 0, dp(8), 0)
                addView(label(name, 15f, bold = true, lines = 1))
                addView(label(highlight(h.body, q), 14f, sub, lines = 2))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(label(Brain.shortTime(this@MainActivity, h.date), 12f, sub, lines = 1))
            setOnClickListener {
                if (picked.isNotEmpty() || pickedTexts.isNotEmpty()) toggleText(h.id)
                else startActivity(ThreadActivity.intent(this@MainActivity, h.address))
            }
            setOnLongClickListener { toggleText(h.id); true } // long-press starts multi-select
        }).also { textRows[h.id] = it })
        if (hits.size > MAX_HIT_ROWS) list.addView(label("…and ${hits.size - MAX_HIT_ROWS} more texts, included in Select all",
            13f, sub).apply { setPadding(dp(20), dp(8), dp(20), 0) })
        paintPicked()
    }

    /** While searching: only the matches. Otherwise: the conversations the current filter shows. */
    private fun selectAll() {
        val (c, t) = selectAllTargets(query.isNotEmpty(), visibleChats, searchPeople, searchHits.map { it.id })
        picked += c; pickedTexts += t
        paintPicked()
    }

    private fun toggleText(id: Long) {
        if (!pickedTexts.remove(id)) pickedTexts += id
        paintPicked()
    }

    /** Matches in bold accent, with the snippet starting near the first match. */
    private fun highlight(body: String, q: String): CharSequence {
        val i = body.indexOf(q, ignoreCase = true)
        val start = if (i > 40) i - 30 else 0
        val text = (if (start > 0) "…" else "") + body.substring(start).replace('\n', ' ')
        return SpannableString(text).apply {
            var j = text.indexOf(q, ignoreCase = true)
            while (j >= 0) {
                setSpan(StyleSpan(Typeface.BOLD), j, j + q.length, 0)
                setSpan(ForegroundColorSpan(col(R.color.accent)), j, j + q.length, 0)
                j = text.indexOf(q, j + q.length, ignoreCase = true)
            }
        }
    }

    private fun loadConvos(): Collection<Convo> {
        val byThread = LinkedHashMap<Long, Convo>()
        // Fast path: Android's conversation index (one row per chat) instead of reading every text.
        runCatching {
            val addr = HashMap<Long, String>()
            contentResolver.query(Uri.parse("content://mms-sms/canonical-addresses"), arrayOf("_id", "address"), null, null, null)
                ?.use { c -> while (c.moveToNext()) addr[c.getLong(0)] = c.getString(1) ?: "?" }
            val unread = HashMap<Long, Int>()
            contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf("thread_id"), "read = 0", null, null)
                ?.use { c -> while (c.moveToNext()) unread.merge(c.getLong(0), 1, Int::plus) }
            contentResolver.query(Uri.parse("content://mms-sms/conversations?simple=true"),
                arrayOf("_id", "date", "recipient_ids", "snippet", "message_count"), null, null, "date DESC")?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(4) == 0) continue // emptied chats linger in the index
                    val id = c.getLong(0)
                    val first = c.getString(2)?.trim()?.split(' ')?.firstOrNull()?.toLongOrNull()
                    byThread[id] = Convo(id, addr[first] ?: "?", c.getString(3) ?: "", c.getLong(1), unread[id] ?: 0)
                }
            }
        }
        byThread.values.forEach { Brain.name(this, it.address) } // warm the contact-name cache off the main thread
        if (byThread.isNotEmpty()) return byThread.values
        // Fallback for phones that hide the index.
        contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("thread_id", "address", "body", "date", "read", "type"),
            null, null, "date DESC")?.use { c ->
            var rows = 0
            while (rows++ < 10000 && c.moveToNext()) {
                val convo = byThread.getOrPut(c.getLong(0)) {
                    Convo(c.getLong(0), c.getString(1) ?: "?", c.getString(2) ?: "", c.getLong(3), 0)
                }
                if (c.getInt(4) == 0 && c.getInt(5) == Telephony.Sms.MESSAGE_TYPE_INBOX) convo.unread++
            }
        }
        return byThread.values
    }

    private fun render(convos: Collection<Convo>, bucket: Int) {
        list.removeAllViews()
        val sub = col(R.color.subtext)

        Updater.card(this)?.let { list.addView(it, cardLp()) }
        isDefault = Brain.isDefault(this)
        if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED || !isDefault) {
            list.addView(card().apply {
                addView(label(if (isDefault) "Allow access to your texts" else "Make SMS Cleaner your messages app", 17f, bold = true))
                addView(label("Needed to read, send, receive and clean up your texts. You can switch back any time in Settings.",
                    14f, sub).apply { setPadding(0, dp(4), 0, dp(12)) })
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    if (isDefault) addView(pill("Allow", col(R.color.accent), col(R.color.onAccent)) {
                        requestPermissions(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS), 1)
                    }) else {
                        addView(pill("Set as default", col(R.color.accent), col(R.color.onAccent)) {
                            @Suppress("DEPRECATION")
                            runCatching { startActivityForResult(Brain.roleIntent(this@MainActivity), ROLE_REQUEST) }
                                .onFailure { openDefaultApps() }
                        })
                        addView(ripple(label("Open Settings", 15f, col(R.color.accent), bold = true).apply {
                            setPadding(dp(16), dp(12), dp(12), dp(12))
                            setOnClickListener { openDefaultApps() }
                        }))
                    }
                })
            }, cardLp())
        }

        tabs.setJunk(bucket)
        val unread = convos.count { it.unread > 0 }
        chips.show(ChatFilter.values().map { if (it == ChatFilter.UNREAD && unread > 0) "${it.title}  $unread" else it.title }, filter.ordinal)
        val visible = convos.filter { filter.shows(it.address, it.unread) }
        visibleChats = visible.map { it.threadId }

        if (visible.isEmpty()) list.addView(vbox(dp(32)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label(if (convos.isEmpty()) "No conversations yet" else filter.empty, 18f, bold = true).apply { setPadding(0, dp(24), 0, dp(4)) })
            if (convos.isEmpty()) addView(label("Tap the pencil to send your first text.", 14f, sub))
        })

        rowViews.clear(); textRows.clear(); pickedTexts.clear()
        searchPeople = emptyList(); searchHits = emptyList()
        picked.retainAll(visibleChats.toSet()) // only what's on screen stays selected
        for (c in visible) list.addView(convoRow(c).also { rowViews[c.threadId] = it })
        paintPicked()
    }

    private fun openDefaultApps() {
        runCatching { startActivity(Brain.defaultAppsIntent()) }
            .onFailure { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
        toast("Choose SMS Cleaner as your SMS app, then come back.")
    }

    private fun togglePicked(id: Long) {
        if (!picked.remove(id)) picked += id
        paintPicked()
    }

    private fun clearPicked() { picked.clear(); pickedTexts.clear(); paintPicked() }

    /** Highlights selected rows and swaps the top bar for the selection bar. */
    private fun paintPicked() {
        for ((id, v) in rowViews) v.setBackgroundColor(if (id in picked) col(R.color.selected) else 0)
        for ((id, v) in textRows) v.setBackgroundColor(if (id in pickedTexts) col(R.color.selected) else 0)
        val n = picked.size + pickedTexts.size
        selBar.show(n, if (query.isEmpty()) "Select all" else "Select all ${searchPeople.size + searchHits.size}")
        normalTop.visibility = if (n == 0) View.VISIBLE else View.GONE
    }

    @Deprecated("Activity API; fine here")
    override fun onBackPressed() {
        if (picked.isNotEmpty() || pickedTexts.isNotEmpty()) clearPicked() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun convoRow(c: Convo) = ripple(LinearLayout(this).apply {
        val name = Brain.name(this@MainActivity, c.address)
        val unread = c.unread > 0
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(14), dp(20), dp(14))
        addView(avatar(name))
        addView(vbox().apply {
            setPadding(dp(14), 0, dp(10), 0)
            addView(label(name, 17f, bold = true, lines = 1))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, 0)
                c.parsed?.let { addView(icon(it.icon(), col(it.tint())).apply { scaleType = ImageView.ScaleType.FIT_CENTER },
                    LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(6) }) }
                addView(label(c.parsed?.summary ?: c.snippet.replace('\n', ' '), 14f,
                    if (unread) col(R.color.text) else col(R.color.subtext), lines = 1))
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(vbox().apply {
            gravity = Gravity.END
            addView(label(Brain.shortTime(this@MainActivity, c.date), 12f,
                if (unread) col(R.color.accent) else col(R.color.subtext)).apply { isSingleLine = true; minWidth = dp(52); gravity = Gravity.END },
                LinearLayout.LayoutParams(-2, -2))
            if (unread) addView(label("${c.unread}", 11f, col(R.color.onAccent), bold = true).apply {
                gravity = Gravity.CENTER
                minWidth = dp(18)
                setPadding(dp(5), 0, dp(5), dp(1))
                background = rounded(col(R.color.accent), dp(9).toFloat())
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        })
        contentDescription = "$name, ${if (unread) "${c.unread} unread, " else ""}${c.parsed?.summary ?: c.snippet}"
        setOnClickListener {
            if (picked.isNotEmpty() || pickedTexts.isNotEmpty()) togglePicked(c.threadId)
            else startActivity(ThreadActivity.intent(this@MainActivity, c.address))
        }
        setOnLongClickListener { togglePicked(c.threadId); true } // long-press starts multi-select
    })

    private fun confirmDeletePicked() {
        if (!Brain.isDefault(this)) return toast("Make SMS Cleaner your messages app first.")
        val ids = picked.toList()
        val texts = searchHits.filter { it.id in pickedTexts && it.threadId !in picked } // whole chats already cover theirs
        val n = ids.size
        val what = listOfNotNull(
            if (n > 0) "$n conversation${if (n == 1) "" else "s"}" else null,
            if (texts.isNotEmpty()) "${texts.size} text${if (texts.size == 1) "" else "s"}" else null,
        ).joinToString(" and ")
        if (what.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Delete $what?")
            .setMessage("They are permanently deleted. SMS Cleaner learns from the received ones as junk " +
                "and updates its junk groups right away.")
            .setPositiveButton("Delete") { _, _ ->
                clearPicked()
                Thread {
                    val received = ArrayList<Sms>()
                    for (id in ids) {
                        val r = Brain.readInbox(this, "thread_id = ?", arrayOf("$id"))
                        if (contentResolver.delete(Telephony.Sms.CONTENT_URI, "thread_id = ?", arrayOf("$id")) > 0) received += r
                    }
                    for (h in texts) if (contentResolver.delete(ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, h.id),
                            null, null) > 0 && h.received) received += h.toSms()
                    Brain.use(this) { it.applyDecision(received, emptyList()) }
                    lastBucket = Brain.scan(this).bucket // re-score everything with what it just learned
                    runOnUiThread {
                        toast("Deleted $what. Learned from ${received.size} received texts.")
                        refresh()
                        if (query.isNotEmpty()) search()
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun askNumber() {
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_PHONE; hint = "Phone number" }
        AlertDialog.Builder(this).setTitle("Start chat").setView(vbox(dp(20)).apply { addView(input) })
            .setPositiveButton("Open") { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) startActivity(ThreadActivity.intent(this, n))
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        const val ROLE_REQUEST = 7
        const val MAX_HIT_ROWS = 300 // texts drawn per search; the rest are still covered by Select all
    }
}
