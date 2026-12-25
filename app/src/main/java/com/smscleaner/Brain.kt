package com.smscleaner

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.provider.ContactsContract
import android.provider.Telephony
import android.text.format.DateUtils
import android.widget.LinearLayout
import java.io.File
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/** One shared learner for every screen and the SMS receiver, kept in memory and saved to files when it changes. */
object Brain {
    const val INBOX_LIMIT = 5000 // shortcut: only the newest 5000 received texts are learned from; raise for bigger inboxes

    /** Every unlearned received text with its junk probability, most junk-like first; [flagged] = pre-ticked (90%+). */
    class Scan(val scored: List<Pair<Sms, Double>>, val flagged: Set<Long>, val docs: Map<String, Int>) {
        val bucket = flagged.size
        val trained = docs.values.all { it > 0 }
    }

    private var learner: Learner? = null
    private var scan: Scan? = null
    @Volatile private var smsChanged = true
    private var watching = false

    @Synchronized
    fun <T> use(ctx: Context, block: (Learner) -> T): T {
        val app = ctx.applicationContext
        val mf = File(app.filesDir, "model.txt")
        val sf = File(app.filesDir, "snapshot.txt")
        val l = learner ?: Learner(
            if (mf.exists()) Classifier.parse(mf.readText()) else Classifier(),
            if (sf.exists()) Learner.parseSnapshot(sf.readText()) else HashMap(),
        ).also { learner = it }
        val learnedBefore = l.model.docs.values.sum()
        val result = block(l)
        if (l.model.docs.values.sum() != learnedBefore || l.dirty) {
            mf.writeText(l.model.serialize())
            sf.writeText(l.serializeSnapshot())
            l.dirty = false
            scan = null // scores changed
        }
        return result
    }

    /** Everything learned so far, as one file's text (see [LearningFile]). */
    fun exportLearning(ctx: Context): String = use(ctx) { LearningFile.pack(it.model.serialize(), it.serializeSnapshot()) }

    /** Replaces what was learned with an exported file. False if the file isn't one. */
    fun importLearning(ctx: Context, text: String): Boolean {
        val (m, s) = LearningFile.unpack(text) ?: return false
        val l = Learner(Classifier.parse(m), Learner.parseSnapshot(s))
        synchronized(this) {
            learner = l
            val dir = ctx.applicationContext.filesDir
            File(dir, "model.txt").writeText(l.model.serialize())
            File(dir, "snapshot.txt").writeText(l.serializeSnapshot())
            scan = null
            smsChanged = true
        }
        return true
    }

    /** Cached scan; recomputed only after texts change or the model learns something. Call off the main thread. */
    fun scan(ctx: Context): Scan {
        watch(ctx)
        synchronized(this) { scan?.let { if (!smsChanged) return it } }
        smsChanged = false
        return use(ctx) { l ->
            val flagged = HashSet<Long>()
            val scored = sync(ctx, l).filter { it.id !in l.model.seen }.map {
                val p = l.model.pJunk(features(it.sender, it.body))
                if (preselected(p)) flagged += it.id
                it to p
            }.sortedByDescending { it.second }
            Scan(scored, flagged, HashMap(l.model.docs))
        }.also { synchronized(this) { scan = it } }
    }

    /** Cached scan if it is still valid, else null (so screens can show it instantly). */
    @Synchronized fun cachedScan(): Scan? = scan.takeIf { !smsChanged }

    private fun watch(ctx: Context) = synchronized(this) {
        if (watching) return@synchronized
        watching = true
        ctx.applicationContext.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true,
            object : ContentObserver(null) { override fun onChange(selfChange: Boolean) { smsChanged = true } })
    }

    fun readInbox(ctx: Context, where: String? = null, args: Array<String>? = null): List<Sms> {
        val out = ArrayList<Sms>()
        ctx.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf("_id", "address", "body"),
            where, args, "_id DESC")?.use { c ->
            while (out.size < INBOX_LIMIT && c.moveToNext()) out += Sms(c.getLong(0), c.getString(1) ?: "?", c.getString(2) ?: "")
        }
        return out
    }

    /** Learn from what changed in the inbox since last time; returns the inbox. */
    private fun sync(ctx: Context, l: Learner): List<Sms> {
        val inbox = readInbox(ctx)
        l.sync(inbox, System.currentTimeMillis(), inbox.size >= INBOX_LIMIT)
        // Wanted from day one: texts in conversations you've replied to, and texts from saved contacts.
        val replied = HashSet<Long>()
        ctx.contentResolver.query(Telephony.Sms.Sent.CONTENT_URI, arrayOf("thread_id"), null, null, null)
            ?.use { c -> while (c.moveToNext()) replied += c.getLong(0) }
        val keep = if (replied.isEmpty()) ArrayList() else readInbox(ctx, "thread_id IN (${replied.joinToString(",")})").toMutableList()
        keep += inbox.filter { it.id !in l.model.seen && it.sender.none { ch -> ch.isLetter() } && name(ctx, it.sender) != it.sender }
        for (m in keep) if (l.model.learn(m.id, features(m.sender, m.body), "keep")) { l.snapshot.remove(m.id); l.dirty = true }
        return inbox
    }

    /** One search match. [received]: an incoming text (deleting it teaches junk). */
    data class Hit(val id: Long, val threadId: Long, val address: String, val body: String, val date: Long, val received: Boolean) {
        fun toSms() = Sms(id, address, body)
    }

    const val SEARCH_LIMIT = 5000

    fun search(ctx: Context, q: String): List<Hit> {
        val out = ArrayList<Hit>()
        ctx.contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("_id", "thread_id", "address", "body", "date", "type"),
            "body LIKE ? OR address LIKE ?", arrayOf("%$q%", "%$q%"), "date DESC")?.use { c ->
            while (out.size < SEARCH_LIMIT && c.moveToNext()) out += Hit(c.getLong(0), c.getLong(1), c.getString(2) ?: "?",
                c.getString(3) ?: "", c.getLong(4), c.getInt(5) == Telephony.Sms.MESSAGE_TYPE_INBOX)
        }
        return out
    }

    private val parsedTexts = ConcurrentHashMap<Pair<Long, Int>, Optional<Parsed>>()

    /** [SmsParser.parse], remembered for this app run. The body is part of the key because Android can reuse a deleted text's id. */
    fun parsed(id: Long, sender: String, body: String): Parsed? {
        if (parsedTexts.size > 20000) parsedTexts.clear()
        return parsedTexts.getOrPut(id to body.hashCode()) { Optional.ofNullable(SmsParser.parse(sender, body)) }.orElse(null)
    }

    /** Time for today's texts, otherwise a short date ("9 Dec"; the year only if it isn't this year). */
    fun shortTime(ctx: Context, date: Long): String = DateUtils.formatDateTime(ctx, date,
        if (DateUtils.isToday(date)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)

    /** True once we hold the SMS role. RoleManager is the source of truth on Android 10+; some phones (MIUI/HyperOS)
     *  are slow to update getDefaultSmsPackage, so it is only a fallback. */
    fun isDefault(ctx: Context): Boolean {
        val held = runCatching {
            val rm = ctx.getSystemService(RoleManager::class.java)
            rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS) && rm.isRoleHeld(RoleManager.ROLE_SMS)
        }.getOrDefault(false)
        return held || runCatching { Telephony.Sms.getDefaultSmsPackage(ctx) == ctx.packageName }.getOrDefault(false)
    }
    fun roleIntent(ctx: Context): Intent = ctx.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_SMS)
    /** The phone's "Default apps" settings page, for when the role dialog doesn't show (some skins hide it). */
    fun defaultAppsIntent(): Intent = Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)

    // shortcut: contact names are loaded once per app run; edits to contacts show after the app restarts.
    @Volatile private var contacts: Map<String, String>? = null
    private fun phoneKey(n: String) = n.filter { it.isDigit() }.takeLast(10)

    /** Contact name for a number (one bulk contacts query, then in-memory) or brand for a business sender, else the address. */
    fun name(ctx: Context, address: String): String {
        if (address.any { it.isLetter() }) return brandName(address)
        val map = contacts ?: loadContacts(ctx) ?: return address
        return map[phoneKey(address)] ?: address
    }

    private fun loadContacts(ctx: Context): Map<String, String>? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val map = HashMap<String, String>()
        runCatching {
            ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME),
                null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val k = phoneKey(c.getString(0) ?: continue)
                    if (k.length >= 6) map.putIfAbsent(k, c.getString(1) ?: continue)
                }
            }
        }
        return map.also { contacts = it }
    }
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.vbox(pad: Int = 0) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
