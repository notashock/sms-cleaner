package com.smscleaner

import java.math.BigDecimal

/** What a business text is really saying, pulled out so it can be shown as a neat card. */
sealed interface Parsed {
    /** One line for chat lists and notifications. */
    val summary: String

    /** A one-time code. [purpose] e.g. "₹500 at AMAZON"; [validMinutes] as the text itself states. */
    data class Otp(val code: String, val purpose: String?, val validMinutes: Int?) : Parsed {
        override val summary get() = "OTP $code" + (purpose?.let { " · $it" } ?: "")
    }

    /** Money that moved. [paise] avoids rounding. [counts]: belongs in spent/received totals. */
    data class Money(val paise: Long, val credit: Boolean, val party: String?, val account: String?, val mode: String?,
                     val ref: String?, val balancePaise: Long?, val failed: Boolean, val counts: Boolean) : Parsed {
        override val summary get() = when {
            failed -> "${rupees(paise)} payment failed"
            credit -> "${rupees(paise)} received"
            else -> "${rupees(paise)} spent"
        } + (party?.let { " · $it" } ?: "")
    }

    /** Something to pay, or an automatic payment coming up. */
    data class Bill(val title: String, val paise: Long?, val due: String?, val minPaise: Long?, val paid: Boolean) : Parsed {
        override val summary get() = title + (paise?.let { " · ${rupees(it)}" } ?: "") +
            (if (paid) " paid" else due?.let { " · due $it" } ?: "")
    }

    /** A parcel or food order. [step]: 0 ordered, 1 shipped, 2 out for delivery, 3 delivered, null = went wrong (see [status]). */
    data class Order(val status: String, val step: Int?, val item: String?, val id: String?, val eta: String?) : Parsed {
        override val summary get() = status + (item?.let { " · $it" } ?: eta?.let { " · $it" } ?: "")
    }

    /** A train, flight or bus booking. */
    data class Trip(val kind: String, val pnr: String, val from: String?, val to: String?, val number: String?,
                    val date: String?, val time: String?, val seat: String?) : Parsed {
        override val summary get() = listOfNotNull(number?.let { "$kind $it" } ?: kind,
            if (from != null && to != null) "$from → $to" else null, date).joinToString(" · ")
    }
}

/** "₹1,23,456.50": Indian digit grouping, paise only when there are any. */
fun rupees(paise: Long): String {
    val whole = (paise / 100).toString()
    val head = whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
    val cents = paise % 100
    return "₹" + (if (head.isEmpty()) "" else "$head,") + whole.takeLast(3) +
        if (cents == 0L) "" else ".%02d".format(java.util.Locale.ROOT, cents)
}

/**
 * Reads common Indian service texts with patterns, entirely on the phone. Anything it isn't sure about returns null and is
 * shown as an ordinary text: a missing card is fine, a wrong one is not.
 */
object SmsParser {
    private fun re(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private const val AMT = """(?:rs|inr|₹)[.:]?\s*([\d,]*\d(?:\.\d{1,2})?)"""
    private const val DATE = """(\d{1,2}[-/ ](?:\d{1,2}|[a-z]{3,9})(?:[-/ ,]+\d{2,4})?\b|\d{4}-\d{2}-\d{2}|\d{1,2}(?:st|nd|rd|th)? ?[a-z]{3}\b(?:[ ']?\d{2,4}\b)?|[a-z]{3} \d{1,2}(?:, ?\d{4})?\b)"""

    /** Null unless the text clearly is one of the known kinds. */
    fun parse(sender: String, body: String): Parsed? {
        val s = sender.trim()
        val business = s.any { it.isLetter() } || s.count { it.isDigit() } in 3..8
        otp(body)?.let { return it }
        // A bank or courier never writes from an ordinary phone number, but scammers do: don't dress those up as real.
        if (!business || s.endsWith("-P", ignoreCase = true)) return null // -P marks promotional senders
        return trip(body) ?: upcoming(body) ?: bill(body, s) ?: money(body) ?: order(body)
    }

    // ---- One-time codes ----

    private const val KW = """(?:otp|one[- ]?time[- ]?(?:password|passcode|pass code|pin|code)|verification code|security code|login code|passcode|auth(?:entication|orization)? code|confirmation code)"""
    private const val CODE = """(?:[a-z]-)?(\d{4,8}|\d{3}[- ]\d{3})(?![\d*]|[.,/-]\d)"""
    private val OTP_FORMS = listOf(
        re("""(?<![\d*x.,/-])$CODE\s+(?:is|as)\s[^.\n]{0,60}?\b$KW\b"""),             // 482913 is your OTP
        re("""\b$KW\b[^\n]{0,160}?\b(?:is|are)\s*:?\s*$CODE"""),                      // OTP for ... is 482913
        re("""\b$KW\b\s*(?:code|no\.?|number)?\s*[:=\-–]?\s*$CODE"""),                // OTP: 482913
        re("""\b(?:use|enter|code)\s*:?\s*$CODE\s+(?:to|for)\s+(?:verify|log ?in|sign ?in|complete|confirm|authenticate)"""),
        re("""\byour [\w ]{1,30} code(?: is|:)\s*$CODE"""),                           // Your WhatsApp code: 123-456
    )
    private val VALID = re("""(?:valid|expires?|expiring)[^.\d\n]{0,30}(\d{1,3})\s*(min|hour|hr|sec)""")
    private val OTP_AMOUNT = re("""$AMT(?:\s+(?:at|on|to|towards)\s+([A-Z][\w&.' -]{1,28}?)(?=\s+(?:on|with|from|using|is|via|for|card|a/c)\b|[.,\n]|$))?""")

    private fun otp(body: String): Parsed.Otp? {
        val m = OTP_FORMS.firstNotNullOfOrNull { it.find(body) } ?: return null
        val code = m.groupValues[1].filter { it.isDigit() }
        val valid = VALID.find(body)?.let {
            val n = it.groupValues[1].toInt()
            when (it.groupValues[2].lowercase()) { "min" -> n; "sec" -> maxOf(1, n / 60); else -> n * 60 }
        }
        val a = OTP_AMOUNT.find(body)
        val purpose = when {
            a != null -> paise(a.groupValues[1])?.let { p -> rupees(p) + (a.groupValues[2].takeIf { it.isNotBlank() }?.let { " at ${it.trim()}" } ?: "") }
            re("""deliver""").containsMatchIn(body) -> "Delivery"
            re("""\b(?:log ?in|sign ?in|logging in)\b""").containsMatchIn(body) -> "Login"
            else -> null
        }
        return Parsed.Otp(code, purpose, valid)
    }

    // ---- Bank, card and UPI transactions ----

    private val DEBIT = re("""\b(?:debited|spent|sent|withdrawn|deducted|dr\b\.?|paid|auto-?debited|purchase of|used for)""")
    private val CREDIT = re("""\b(?:credited|received|deposited|refunded|reversed|cr\b\.?)""")
    private val ACCOUNT = re("""\b(?:a/?c|acct?|account|card)\b\.?(?:\s*(?:no|number|ending|ending with|ending in|with|in)\b\.?)*[\s:]*((?:[x*.•]+\s?)?\d{3,}|[x*]+\d{2,})""")
    private val UPI = re("""\bupi\b|\bvpa\b|[\w.-]{2,}@[a-z]{2,}\b(?!\.)""")
    private val REF = re("""\b(?:upi ?ref(?:erence)?(?: ?no)?|ref(?:erence)?(?: ?(?:no|number|id))?|utr|rrn|txn ?(?:id|no)|imps|upi)\b[\s.:#/-]*(?:P2[MA]/)?(\d{6,22})""")
    private val BALANCE = re("""\b(?:avl|avbl)?(?:bal(?:ance)?|bal\.)(?: is| in [^.\n]{0,25} is)?[\s:.-]*(?:$AMT)""")
    private val MONEY_TALK = re("""\b(?:loan|pre-?approved|apply|eligible|offer|cashback up ?to|win|request(?:ed|ing)?|will be|to be|due)\b""")
    private val FAILED = re("""\b(?:declined|failed|unsuccessful|could not be processed|not processed)\b""")
    private val AMOUNT = re(AMT)
    private val BARE_AMOUNT = re("""\b(?:debited|credited)\s+(?:by|for|with)\s+([\d,]*\d(?:\.\d{1,2})?)\b(?!/)""") // SBI: "debited by 20.0"
    private val NOT_THE_AMOUNT = re("""\b(?:(?:avl|avbl)?bal(?:ance)?|limit|lmt|avl|avbl)\b[^\d\n]{0,25}$""")

    private fun money(body: String): Parsed.Money? {
        val d = DEBIT.find(body)
        val c = CREDIT.find(body)
        val failed = FAILED.containsMatchIn(body)
        val refund = re("""\b(?:refund(?:ed)?|reversed|reversal)\b""").containsMatchIn(body)
        if (d == null && c == null && !failed) return null
        val account = ACCOUNT.find(body)?.groupValues?.get(1)?.filter { it.isDigit() }?.takeLast(4)
        val ref = REF.find(body)?.groupValues?.get(1)
        // Proof that it is a real transaction and not "Rs 500 credited to your game wallet, play now!"
        if (account == null && !(ref != null && UPI.containsMatchIn(body))) return null
        val verbAt = listOfNotNull(d?.range?.first, c?.range?.first).minOrNull() ?: 0
        // Talk of offers or future payments around the amount means nothing moved yet.
        if (MONEY_TALK.containsMatchIn(body.take(verbAt + 12)) && !refund) return null
        val paise = AMOUNT.findAll(body).firstOrNull { !NOT_THE_AMOUNT.containsMatchIn(body.take(it.range.first)) }
            ?.let { paise(it.groupValues[1]) }
            ?: BARE_AMOUNT.find(body)?.let { paise(it.groupValues[1]) } ?: return null
        if (paise == 0L) return null
        // "debited ...; SWIGGY credited": whichever comes first is about your account.
        val credit = if (refund && c != null) true else c != null && (d == null || c.range.first < d.range.first)
        val toCard = credit && !refund && re("""\bcredit card\b|\bcard (?:ending|xx)""").containsMatchIn(body) // paying your own card bill
        val mode = when {
            re("""\bATM\b|\bwithdrawn\b""").containsMatchIn(body) -> "ATM"
            UPI.containsMatchIn(body) -> "UPI"
            re("""\bNEFT\b""").containsMatchIn(body) -> "NEFT"
            re("""\bIMPS\b""").containsMatchIn(body) -> "IMPS"
            re("""\bRTGS\b""").containsMatchIn(body) -> "RTGS"
            re("""\bcard\b""").containsMatchIn(body) -> "Card"
            else -> null
        }
        return Parsed.Money(paise, credit, party(body, credit), account, mode, ref,
            BALANCE.find(body)?.let { paise(it.groupValues[1]) }, failed, counts = !failed && !toCard)
    }

    private const val END = """(?=\s*(?:\bon\b|\bdated?\b|\bref|\bvia\b|\bthru\b|\bthrough\b|\bupi\b|\busing\b|\bavl|\bavbl|\bavail|\bbal\b|\bis\b|\bhas\b|\bif\b|\bnot you|\blimit|\bfrom\b|\bfor\b|\bwas\b|\bcredited\b|[\n(;,]|\.(?:\s|$)|\.(?=[A-Z])|-\s|$))"""
    private val PAID_TO = listOf(
        re(""";\s*([^;\n]{2,40}?)\s+credited"""),                                   // ICICI: "; SWIGGY credited"
        re("""UPI/(?:P2[MA]|CR|DR)/\d+/([^/\n]{2,40})"""),                          // Axis: UPI/P2M/534/SWIGGY
        re("""\b(?:trf to|transferred to|paid to|cr\.? to|towards)\s+([\w][^\n]{1,40}?)$END"""),
        re("""\b(?:to|at)\s+(?!hdfc bank a|your|a/c|ac\b|bank|\d{4,}|report|block|know)([\w][^\n]{1,40}?)$END"""),
    )
    private val PAID_BY = listOf(
        re("""UPI/(?:P2[MA]|CR|DR)/\d+/([^/\n]{2,40})"""),
        re("""\bfrom\s+(?:VPA\s+)?(?!your|a/c|ac\b)([\w][^\n]{1,40}?)$END"""),
        re("""\b(?:by|info)[: ]+(?!a/c|rs|inr|neft\b|imps\b|upi\b|\d)([\w][^\n]{1,40}?)$END"""),
    )

    private fun party(body: String, credit: Boolean): String? = (if (credit) PAID_BY else PAID_TO).firstNotNullOfOrNull { r ->
        r.find(body)?.groupValues?.get(1)?.trim(' ', '.', '-', '*', ':')?.takeIf { it.length >= 2 && it.any(Char::isLetter) }
    }?.removePrefix("VPA ")?.let { if (it.length > 28) it.take(27).trimEnd() + "…" else it }

    // ---- Bills and upcoming automatic payments ----

    private val UPCOMING = re("""\b(?:will|shall|is scheduled to|to) be (?:auto-?)?(?:debited|deducted|charged)\b""")
    private val DUE_DATE = re("""\b(?:due(?: date)?(?: is| on| by|:| -)*|(?:pay|payable) (?:by|before)|last date(?: is|:)?|expir(?:es|ing|y)(?: on| date)?:?)\s*(?:dt\.?\s*)?$DATE""")
    private val ON_DATE = re("""\b(?:on|by|dt)\s+$DATE""")
    private val MIN_DUE = re("""\bmin(?:imum)?\.?\s*(?:amt|amount|payment)?\.?\s*(?:due)?[\s:.]*(?:is|of)?\s*$AMT""")
    private val BILLISH = re("""\b(?:bill|statement|total due|amount due|amt due|payment due|premium|emi|recharge|plan)\b""")

    private fun upcoming(body: String): Parsed.Bill? {
        if (!UPCOMING.containsMatchIn(body)) return null
        val amount = AMOUNT.find(body)?.let { paise(it.groupValues[1]) } ?: return null
        val forWhat = re("""\b(?:for|towards)\s+(?!rs|inr|your|the)([\w][^\n]{1,30}?)$END""").find(body)?.groupValues?.get(1)?.trim()
        return Parsed.Bill("Autopay" + (forWhat?.let { " $it" } ?: ""), amount, ON_DATE.find(body)?.groupValues?.get(1), null, false)
    }

    private fun bill(body: String, sender: String): Parsed.Bill? {
        if (!BILLISH.containsMatchIn(body)) return null
        val title = when {
            re("""\bcredit card|\bcard\b""").containsMatchIn(body) -> "Credit card bill"
            re("""\belectricity|\bpower bill|\bdiscom|\bconsumer no""").containsMatchIn(body) -> "Electricity bill"
            re("""\bpremium\b""").containsMatchIn(body) -> "Insurance premium"
            re("""\bEMI\b""").containsMatchIn(body) -> "EMI"
            re("""\bgas\b""").containsMatchIn(body) -> "Gas bill"
            re("""\b(?:plan|recharge|pack)\b""").containsMatchIn(body) -> "Plan expiry"
            re("""\b(?:broadband|fiber|fibre|internet)\b""").containsMatchIn(body) -> "Broadband bill"
            re("""\b(?:postpaid|mobile)\b""").containsMatchIn(body) -> "Mobile bill"
            else -> "${groupKey(sender).uppercase()} bill"
        }
        val min = MIN_DUE.find(body)
        val amount = AMOUNT.findAll(body).firstOrNull { min == null || it.range.first !in min.range }?.let { paise(it.groupValues[1]) }
        // Money that left a bank account is a transaction; a biller saying "payment received" is a paid bill.
        if (ACCOUNT.containsMatchIn(body) && re("""\b(?:debited|credited|spent|sent|withdrawn|received)\b""").containsMatchIn(body)
            && !re("""\bdue\b""").containsMatchIn(body)) return null
        if (amount != null && re("""\bpayment\b[^.\n]{0,60}\b(?:received|successful)\b|\breceived\b[^.\n]{0,40}\bpayment\b""").containsMatchIn(body))
            return if (re("""\bdue (?:date|on|by)\b""").containsMatchIn(body)) null else Parsed.Bill(title, amount, null, null, true)
        val due = DUE_DATE.find(body)?.groupValues?.get(1) ?: return null // no date, no card
        if (amount == null && title != "Plan expiry") return null
        // In a plan-expiry text the amounts are usually recharge offers, not what you owe.
        return Parsed.Bill(title, amount.takeIf { title != "Plan expiry" }, due, min?.let { paise(it.groupValues[1]) }, false)
    }

    // ---- Deliveries ----

    private val PARCEL = re("""\b(?:order|package|parcel|shipment|delivery|consignment|item|courier|awb)\b""")
    private val ORDER_ID = re("""\b(?:awb|tracking|order|shipment|consignment|docket)\s*(?:id|no|number|#)?[\s.:#-]*([A-Z]{0,5}[-\d][\dA-Z-]{5,24})\b""")
    private val ITEM = re("""\b(?:order|package|parcel|shipment)\s+(?:of|for|with|containing)\s+(?!rs|inr|your)["“']?([A-Z][^"”\n]{2,45}?)["”']?(?=\s+(?:has|is|was|will|from|with|by|on|worth)\b|[.,(\n]|$)""")
    private val ETA = re("""\b(?:by|on|arriving|expected(?: by| on)?|today by|before)\s+(today|tomorrow|(?:mon|tues|wednes|thurs|fri|satur|sun)day|\d{1,2}(?::\d{2})? ?[ap]m|$DATE)""")

    private fun order(body: String): Parsed.Order? {
        if (!PARCEL.containsMatchIn(body)) return null
        fun has(p: String) = re(p).containsMatchIn(body)
        val (status, step) = when {
            has("""\b(?:order|shipment|item|package)\b[^.\n]{0,60}\b(?:has been|is|was) cancell?ed\b""") -> "Cancelled" to null
            has("""\b(?:could not|couldn't|unable to|failed to) (?:be )?deliver|\bdelivery (?:attempt )?failed|\bundelivered\b""") -> "Delivery failed" to null
            has("""\bout for delivery\b""") -> "Out for delivery" to 2
            has("""\b(?:will|to|shall) be delivered\b""") -> "On the way" to 1
            has("""(?:\b(?:has been|have been|was|is|successfully) |^|: ?)delivered\b""") -> "Delivered" to 3
            has("""\b(?:has been|is|was|have) (?:shipped|dispatched|picked up)\b|^(?:shipped|dispatched)\b|\bin transit\b|\bon (?:its|the) way\b|\barriving (?:today|tomorrow|on|by)\b""") -> "On the way" to 1
            has("""\border\b[^.\n]{0,60}\b(?:placed|confirmed|received|accepted)\b""") -> "Order placed" to 0
            else -> return null
        }
        return Parsed.Order(status, step, ITEM.find(body)?.groupValues?.get(1)?.trim(),
            ORDER_ID.find(body)?.groupValues?.get(1)?.takeIf { id -> id.count(Char::isDigit) >= 4 },
            if (step == 3 || step == null) null else ETA.find(body)?.groupValues?.get(1))
    }

    // ---- Travel ----

    private val PNR = Regex("""\bPNR\b(?i:\s*(?:no|number|is))?[\s.:#-]*(\d{10}|(?!STATUS|NUMBER)[A-Z0-9]{6})\b""")
    private val FLIGHT = Regex("""\b(6E|AI|UK|SG|QP|IX|I5|9I)[- ]?(\d{2,4})\b""")
    private val TRAIN = Regex("""\b(?i:trn|train)(?i:\s*(?:no|number))?[\s.:-]*(\d{5})\b""")
    private val ROUTE = Regex("""\b([A-Z]{2,5})\s*(?:-|–|→|to|TO)\s*([A-Z]{2,5})\b""")
    private val FROM_TO = Regex("""\b(?i:from)\s+([A-Z][A-Za-z]{2,20})\s+(?i:to)\s+([A-Z][A-Za-z]{2,20})\b""")
    private val JOURNEY = re("""\b(?:doj|date of journey|journey date|dep(?:arture)?(?: date)?|on|dt)[\s.:-]*$DATE""")
    private val DEPART = re("""\b(?:dp|dep|departs?|departure|std|boarding|at)\b[^\d\n]{0,12}(\d{1,2}:\d{2}(?: ?[ap]m)?)""")
    private val SEAT = Regex("""\b(?:CNF/)?([A-HMS][A-Z]?\d{1,2})[ ,/-]+(\d{1,2})\b""")
    private val WAIT = Regex("""\b((?:GN|RL|PQ|TQ)?WL|RAC)[ /-]*(\d{1,3})\b""")
    private val BUS_SEAT = re("""\bseats?(?: no\.?s?)?[\s.:]*([A-Z]?\d{1,2}[A-Z]?)\b""")

    private fun trip(body: String): Parsed.Trip? {
        val pnr = PNR.find(body)?.groupValues?.get(1) ?: return null
        val flight = FLIGHT.find(body)
        val train = TRAIN.find(body)?.groupValues?.get(1)
        val kind = when {
            train != null || pnr.length == 10 -> "Train"
            flight != null || re("""\bflight\b""").containsMatchIn(body) -> "Flight"
            re("""\bbus\b""").containsMatchIn(body) -> "Bus"
            else -> return null
        }
        val route = ROUTE.findAll(body).firstOrNull { "PNR" !in it.groupValues } ?: FROM_TO.find(body)
        val wait = WAIT.find(body)
        val seat = when {
            wait != null -> "${wait.groupValues[1]} ${wait.groupValues[2]}"
            kind == "Train" -> SEAT.find(body)?.let { "${it.groupValues[1]} · ${it.groupValues[2]}" }
            else -> BUS_SEAT.find(body)?.groupValues?.get(1)
        }
        return Parsed.Trip(kind, pnr, route?.groupValues?.get(1), route?.groupValues?.get(2),
            if (kind == "Train") train else flight?.let { "${it.groupValues[1]} ${it.groupValues[2]}" },
            JOURNEY.find(body)?.groupValues?.get(1), DEPART.find(body)?.groupValues?.get(1), seat)
    }

    private fun paise(s: String): Long? = runCatching {
        BigDecimal(s.replace(",", "")).movePointRight(2).toLong()
    }.getOrNull()
}

/** Spent and received over a set of transactions, counting a payment once even if two texts report it (same reference). */
fun moneyTotals(items: List<Parsed.Money>): Pair<Long, Long> {
    val real = items.filter { it.counts }.distinctBy { m -> m.ref?.let { listOf(it, m.credit, m.paise) } ?: Any() }
    return real.filter { !it.credit }.sumOf { it.paise } to real.filter { it.credit }.sumOf { it.paise }
}

private val BRANDS = mapOf(
    "hdfcbk" to "HDFC Bank", "hdfcbank" to "HDFC Bank", "icicib" to "ICICI Bank", "icicit" to "ICICI Bank", "sbiinb" to "SBI",
    "sbiupi" to "SBI", "sbipsg" to "SBI", "cbssbi" to "SBI", "atmsbi" to "SBI", "sbicrd" to "SBI Card", "axisbk" to "Axis Bank",
    "kotakb" to "Kotak Bank", "pnbsms" to "PNB", "bobtxn" to "Bank of Baroda", "bobsms" to "Bank of Baroda", "canbnk" to "Canara Bank",
    "unionb" to "Union Bank", "idfcfb" to "IDFC First Bank", "indusb" to "IndusInd Bank", "yesbnk" to "Yes Bank", "fedbnk" to "Federal Bank",
    "paytmb" to "Paytm", "ipaytm" to "Paytm", "phonpe" to "PhonePe", "amazon" to "Amazon", "flpkrt" to "Flipkart", "fkrtin" to "Flipkart",
    "myntra" to "Myntra", "meesho" to "Meesho", "swiggy" to "Swiggy", "zomato" to "Zomato", "blnkit" to "Blinkit", "dlhvry" to "Delhivery",
    "bludrt" to "Blue Dart", "ekartl" to "Ekart", "irctci" to "IRCTC", "irctc" to "IRCTC", "indigo" to "IndiGo", "airind" to "Air India",
    "redbus" to "redBus", "airtel" to "Airtel", "jioinf" to "Jio", "jiopay" to "Jio", "vicare" to "Vi", "olacab" to "Ola", "uberin" to "Uber",
    "bescom" to "BESCOM", "epfoho" to "EPFO", "uidai" to "UIDAI", "aadhar" to "Aadhaar",
)

/** A readable name for a business sender: "VM-HDFCBK-S" is "HDFC Bank"; ones not listed show their code ("VM-ACTGRP-S" is "ACTGRP"). */
fun brandName(address: String): String = groupKey(address).let { BRANDS[it] ?: it.uppercase() }
