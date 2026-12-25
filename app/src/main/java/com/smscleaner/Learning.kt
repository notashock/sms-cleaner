package com.smscleaner

import kotlin.math.exp
import kotlin.math.ln

data class Sms(val id: Long, val sender: String, val body: String)

/** Tokens for one text: sender, sender brand (e.g. "AMAZON" from "VM-AMAZON-S"), sender kind, links, words. */
fun features(sender: String, body: String): Set<String> {
    val s = sender.lowercase().filterNot { it.isWhitespace() }
    val kind = when {
        s.any { it.isLetter() } -> "alpha"
        s.count { it.isDigit() } <= 6 -> "short"
        else -> "phone"
    }
    return buildSet {
        add("from:$s")
        add("kind:$kind")
        if (kind == "alpha") {
            add("brand:${groupKey(sender)}")
            // Indian sender IDs end in -P (promotional), -S (service), -T (transactional) or -G (government).
            s.split('-').takeIf { it.size >= 2 && it.last().length == 1 }?.let { add("suffix:${it.last()}") }
        }
        if (Regex("https?://|www\\.|bit\\.ly", RegexOption.IGNORE_CASE).containsMatchIn(body)) add("has:link")
        Regex("[a-z]{3,}").findAll(body.lowercase()).forEach { add("w:${it.value}") }
    }
}

/** Who a text is "from" for grouping: the brand for business senders ("VM-AMAZON-S" and "JD-AMAZON" → "amazon"), else the number. */
fun groupKey(sender: String): String {
    val s = sender.lowercase().filterNot { it.isWhitespace() }
    return if (s.any { it.isLetter() }) s.split('-').maxBy { it.length } else s
}

const val JUNK_THRESHOLD = 0.9

/** Confidence groups on the cleanup screen, most sure first: (lowest junk probability, label). */
val CONFIDENCE_TIERS = listOf(0.99 to "99%+", 0.90 to "90%+", 0.75 to "75%+", 0.50 to "50%+")
const val UNDER_50_LABEL = "Under 50%"

/** Texts at or above this are ticked every time the cleanup screen loads a fresh scan (app start, after relearning). */
const val PRESELECT_MIN = JUNK_THRESHOLD

/** Which group a junk probability falls in: an index into [CONFIDENCE_TIERS], or its size for "Under 50%". */
fun confidenceTier(p: Double): Int = CONFIDENCE_TIERS.indexOfFirst { p >= it.first }.let { if (it < 0) CONFIDENCE_TIERS.size else it }

fun tierLabel(tier: Int): String = CONFIDENCE_TIERS.getOrNull(tier)?.second ?: UNDER_50_LABEL

/** Pre-ticked on the cleanup screen. Only ticks: nothing is deleted until the user confirms. */
fun preselected(p: Double) = p >= PRESELECT_MIN

/** Naive Bayes: junk vs keep. */
class Classifier {
    val counts = mapOf("junk" to HashMap<String, Int>(), "keep" to HashMap<String, Int>())
    val docs = hashMapOf("junk" to 0, "keep" to 0)
    /** Text id -> how it was learned: 'j' junk, 'k' keep, '?' unknown (saved by an older version). */
    val labels = HashMap<Long, Char>()
    val seen: Set<Long> get() = labels.keys

    private var stats: DoubleArray? = null // [vocab, junk token total, keep token total]; rebuilt after learning

    /**
     * Learn a text as [cls]. Already-learned texts are skipped, unless [relabel]: then a text learned the other way
     * is moved (e.g. a "keep" text you later delete becomes junk), so your latest decision wins.
     */
    fun learn(id: Long, toks: Set<String>, cls: String, relabel: Boolean = false): Boolean {
        val prev = labels[id]
        if (prev != null) {
            if (!relabel || prev == cls[0] || prev == '?') return false
            val old = if (prev == 'j') "junk" else "keep"
            val c = counts.getValue(old)
            toks.forEach { t -> c.computeIfPresent(t) { _, n -> (n - 1).takeIf { it > 0 } } }
            docs[old] = maxOf(0, docs.getValue(old) - 1)
        }
        labels[id] = cls[0]
        toks.forEach { counts.getValue(cls).merge(it, 1, Int::plus) }
        docs[cls] = docs.getValue(cls) + 1
        stats = null
        return true
    }

    fun trained() = docs.values.all { it > 0 }

    /**
     * Pre-tick only what looks like junk AND comes from a sender you've deleted from before (or is marked promotional).
     * Stops "you deleted some business texts" turning into "every bank alert is junk".
     */
    fun flags(toks: Set<String>, p: Double) = p >= JUNK_THRESHOLD && ("suffix:p" in toks ||
        toks.any { (it.startsWith("from:") || it.startsWith("brand:")) && (counts.getValue("junk")[it] ?: 0) > 0 })

    fun pJunk(toks: Set<String>): Double {
        if (!trained()) return 0.0 // untrained: never bucket anything on its own
        val st = stats ?: doubleArrayOf(
            (counts.getValue("junk").keys + counts.getValue("keep").keys).size.toDouble(),
            counts.getValue("junk").values.sum().toDouble(),
            counts.getValue("keep").values.sum().toDouble(),
        ).also { stats = it }
        val total = docs.values.sum().toDouble()
        fun score(cls: String): Double {
            val c = counts.getValue(cls)
            val denom = st[if (cls == "junk") 1 else 2] + st[0]
            return ln(docs.getValue(cls) / total) + toks.sumOf { ln(((c[it] ?: 0) + 1) / denom) }
        }
        return 1 / (1 + exp((score("keep") - score("junk")).coerceIn(-700.0, 700.0)))
    }

    fun serialize() = buildString {
        append("docs\t${docs["junk"]}\t${docs["keep"]}\n")
        append("seen\t${labels.entries.joinToString(",") { "${it.key}${it.value}" }}\n")
        for ((cls, c) in counts) for ((t, n) in c) append("$cls\t$t\t$n\n")
    }

    companion object {
        fun parse(text: String) = Classifier().apply {
            for (line in text.lineSequence()) {
                val p = line.split('\t')
                when {
                    p[0] == "docs" -> { docs["junk"] = p[1].toInt(); docs["keep"] = p[2].toInt() }
                    p[0] == "seen" -> p[1].split(',').filter { it.isNotEmpty() }.forEach {
                        if (!it.last().isDigit()) labels[it.dropLast(1).toLong()] = it.last() else labels[it.toLong()] = '?'
                    }
                    p.size == 3 && p[0] in counts -> counts.getValue(p[0])[p[1]] = p[2].toInt()
                }
            }
        }
    }
}

/**
 * Watches the inbox between app opens and learns on its own:
 * a text that vanished = you deleted it (junk); one that stays KEEP_AFTER_MS after the app first saw it = keep.
 * Texts already in the inbox at first launch are never learned as keep (the inbox may be full of junk).
 */
class Learner(val model: Classifier, val snapshot: HashMap<Long, Pair<Long, Set<String>>> = HashMap()) {
    /** Set when the snapshot changes, so the owner knows to save it. */
    var dirty = false

    /** [capped]: the inbox read stopped at a row limit, so older ids missing from it are not deletions. */
    fun sync(inbox: List<Sms>, now: Long, capped: Boolean) {
        val present = inbox.mapTo(HashSet()) { it.id }
        val floor = if (capped && inbox.isNotEmpty()) inbox.minOf { it.id } else Long.MIN_VALUE
        val firstRun = snapshot.isEmpty() && model.seen.isEmpty()
        val it = snapshot.entries.iterator()
        while (it.hasNext()) {
            val (id, entry) = it.next()
            val (firstSeen, toks) = entry
            when {
                id < floor -> { it.remove(); dirty = true }
                id !in present -> { model.learn(id, toks, "junk"); it.remove(); dirty = true }
                firstSeen >= 0 && now - firstSeen > KEEP_AFTER_MS -> { model.learn(id, toks, "keep"); it.remove(); dirty = true }
            }
        }
        for (m in inbox) if (m.id !in snapshot && m.id !in model.seen) {
            snapshot[m.id] = (if (firstRun) -1L else now) to features(m.sender, m.body)
            dirty = true
        }
    }

    /** User pressed Go ahead: [deleted] are junk; [rescued] were bucketed but unticked, so keep. */
    fun applyDecision(deleted: List<Sms>, rescued: List<Sms>) {
        for (m in deleted) { model.learn(m.id, features(m.sender, m.body), "junk", relabel = true); snapshot.remove(m.id) }
        for (m in rescued) { model.learn(m.id, features(m.sender, m.body), "keep", relabel = true); snapshot.remove(m.id) }
        dirty = true
    }

    fun serializeSnapshot() = buildString {
        for ((id, e) in snapshot) append("$id\t${e.first}\t${e.second.joinToString(" ")}\n")
    }

    companion object {
        const val KEEP_AFTER_MS = 7L * 24 * 60 * 60 * 1000

        fun parseSnapshot(text: String) = HashMap<Long, Pair<Long, Set<String>>>().apply {
            for (line in text.lineSequence()) {
                val p = line.split('\t')
                if (p.size == 3) this[p[0].toLong()] = p[1].toLong() to p[2].split(' ').filter { it.isNotEmpty() }.toSet()
            }
        }
    }
}

/** One file holding everything the app learned, for Export/Import (so it survives an uninstall). */
object LearningFile {
    private const val HEADER = "sms-cleaner-learning 1"
    private const val MODEL = "=== model"
    private const val SNAPSHOT = "=== snapshot"

    fun pack(model: String, snapshot: String) = "$HEADER\n$MODEL\n$model\n$SNAPSHOT\n$snapshot"

    /** (model, snapshot) text, or null if this isn't an SMS Cleaner learning file. */
    fun unpack(text: String): Pair<String, String>? {
        val t = text.replace("\r\n", "\n")
        if (!t.startsWith("$HEADER\n")) return null
        val m = t.indexOf("\n$MODEL\n").takeIf { it >= 0 } ?: return null
        val s = t.indexOf("\n$SNAPSHOT\n", m).takeIf { it >= 0 } ?: return null
        return t.substring(m + MODEL.length + 2, s) to t.substring(s + SNAPSHOT.length + 2)
    }
}

/**
 * What "Select all" picks: while searching, only what the search found (matching conversations and texts);
 * otherwise every conversation on screen. Returns (conversation ids, text ids).
 */
fun selectAllTargets(searching: Boolean, allConvos: Collection<Long>, matchedConvos: Collection<Long>,
                     matchedTexts: Collection<Long>): Pair<Set<Long>, Set<Long>> =
    if (searching) matchedConvos.toSet() to matchedTexts.toSet() else allConvos.toSet() to emptySet()

/** The filter chips above the conversation list. */
enum class ChatFilter(val title: String, val empty: String) {
    ALL("All", "No conversations yet"),
    UNREAD("Unread", "You're all caught up"),
    PEOPLE("People", "No chats with people yet"),
    BUSINESS("Businesses", "No business texts yet");

    fun shows(address: String, unread: Int): Boolean {
        val person = address.none { it.isLetter() } && address.count { it.isDigit() } > 8 // short codes are businesses
        return when (this) { ALL -> true; UNREAD -> unread > 0; PEOPLE -> person; BUSINESS -> !person }
    }
}
