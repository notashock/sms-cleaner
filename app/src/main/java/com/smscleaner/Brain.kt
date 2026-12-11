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

/** One shared learner for every screen and the SMS receiver, kept in memory and saved to files when it changes. */
object Brain {
    const val INBOX_LIMIT = 5000 // shortcut: only the newest 5000 received texts are learned from; raise for bigger inboxes

    /** Every unlearned received text with its junk probability, most junk-like first. */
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

    /** Cached scan; recomputed only after texts change or the model learns something. Call off the main thread. */
    fun scan(ctx: Context): Scan {
        watch(ctx)
        synchronized(this) { scan?.let { if (!smsChanged) return it } }
        smsChanged = false
        return use(ctx) { l ->
            val flagged = HashSet<Long>()
            val scored = sync(ctx, l).filter { it.id !in l.model.seen }.map {
                val toks = features(it.sender, it.body)
                val p = l.model.pJunk(toks)
                if (l.model.flags(toks, p)) flagged += it.id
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

    data class Hit(val address: String, val body: String, val date: Long)

    fun search(ctx: Context, q: String): List<Hit> {
        val out = ArrayList<Hit>()
        ctx.contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("address", "body", "date"),
            "body LIKE ? OR address LIKE ?", arrayOf("%$q%", "%$q%"), "date DESC")?.use { c ->
            while (out.size < 100 && c.moveToNext()) out += Hit(c.getString(0) ?: "?", c.getString(1) ?: "", c.getLong(2))
        }
        return out
    }

    /** Time for today's texts, otherwise a short date ("9 Dec"; the year only if it isn't this year). */
    fun shortTime(ctx: Context, date: Long): String = DateUtils.formatDateTime(ctx, date,
        if (DateUtils.isToday(date)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)

    fun isDefault(ctx: Context) = Telephony.Sms.getDefaultSmsPackage(ctx) == ctx.packageName
    fun roleIntent(ctx: Context): Intent = ctx.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_SMS)

    // shortcut: contact names are loaded once per app run; edits to contacts show after the app restarts.
    @Volatile private var contacts: Map<String, String>? = null
    private fun phoneKey(n: String) = n.filter { it.isDigit() }.takeLast(10)

    /** Contact name for a number (one bulk contacts query, then in-memory), else the address itself. */
    fun name(ctx: Context, address: String): String {
        if (address.any { it.isLetter() }) return address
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
