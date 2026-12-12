package app.selects.mobile

import java.time.LocalDate
import java.time.ZoneId

/**
 * What the text in a photo says about it: when a ticket, receipt or code stops being useful, and
 * whether it shows an ID or card someone could misuse. Pure functions over the text read on the
 * phone (ML Kit), so they can be tested and tuned without a device.
 */
object PhotoNotes {
    private const val DAY = 86_400_000L

    // ---- Done its job --------------------------------------------------------------------------

    /** Why a photo of information stops being needed, and when. [basis]: what that rests on ("travel 14 Mar"). */
    data class Useful(val until: Long, val what: String, val basis: String = "")

    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val numeric = Regex("""\b(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2}|\d{4})\b""")
    private val iso = Regex("""\b(20\d{2})-(\d{1,2})-(\d{1,2})\b""")
    private val dayMonth = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?[\s\-]+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?,?(?:[\s\-]+(\d{4}|\d{2}))?\b""")
    private val monthDay = Regex("""\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?(?:\s+(\d{4}))?\b""")

    /**
     * Dates written in [text], read the Indian way (day before month) unless that is impossible.
     * A date without a year takes the year of [taken], or the next one if that is long past.
     */
    fun dates(text: String, taken: LocalDate): List<LocalDate> {
        val t = text.lowercase()
        val out = ArrayList<LocalDate>()
        fun year(y: String?): Int? =
            when {
                y == null -> null
                y.length == 2 -> 2000 + y.toInt()
                else -> y.toInt()
            }
        fun add(y: Int?, m: Int, d: Int) {
            val date =
                runCatching {
                    if (y != null) LocalDate.of(y, m, d)
                    else LocalDate.of(taken.year, m, d).let { if (it.isBefore(taken.minusDays(60))) it.plusYears(1) else it }
                }.getOrNull() ?: return
            out += date
        }
        numeric.findAll(t).forEach { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            val y = year(m.groupValues[3])
            if (b > 12 && a <= 12) add(y, a, b) else add(y, b, a)
        }
        iso.findAll(t).forEach { m -> add(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }
        dayMonth.findAll(t).forEach { m -> add(year(m.groupValues[3].ifEmpty { null }), months.indexOf(m.groupValues[2]) + 1, m.groupValues[1].toInt()) }
        monthDay.findAll(t).forEach { m -> add(year(m.groupValues[3].ifEmpty { null }), months.indexOf(m.groupValues[1]) + 1, m.groupValues[2].toInt()) }
        // Only dates near when the photo was taken: birth dates and far-off expiries say nothing.
        return out.filter { !it.isBefore(taken.minusDays(400)) && !it.isAfter(taken.plusDays(400)) }.distinct().sorted()
    }

    private fun has(text: String, vararg words: String) = words.any { Regex("""\b$it\b""", RegexOption.IGNORE_CASE).containsMatchIn(text) }

    /** Records worth keeping for good, whatever else they look like: health, visas, bank papers, property, SIM cards. */
    private fun keepsake(text: String) =
        has(
            text, "patient", "diagnosis", "investigation", "prescription", "hospital", "clinic", "pathology", "lab report",
            "visa application", "application id", "immigration", "consulate", "embassy", "residence permit",
            "account statement", "statement of account", "passbook", "cheque", "ledger", "cust id", "customer id", "od limit",
            "sale value", "registry", "agreement", "affidavit", "policy no", "policy number", "certificate", "marksheet",
            "iccid", "imsi", "puk", "permit", "patent", "trade marks",
            "ctc", "offer letter", "appointment letter", "insurance", "insured", "proposal", "resume", "curriculum vitae",
        )

    private val price = Regex("""(?:₹|rs\.?|inr)\s?\d|\b\d{2,5}(?:\.\d{2})?\b""", RegexOption.IGNORE_CASE)
    private val code = Regex("""\b\d{4,8}\b""")

    /**
     * When a photo of information stops being useful, from its text and content tags. Null when it
     * is not that kind of photo (or might be kept for good: IDs, certificates, records). The text
     * must say what the photo is; a tag alone ("looks like a payment") is not enough, because a
     * game scoreboard or a job post looks like one to the image model too.
     */
    fun useful(text: String, tags: Map<String, Float>, takenMs: Long, zone: ZoneId = ZoneId.systemDefault()): Useful? {
        if (sensitive(text).isNotEmpty() || keepsake(text)) return null
        fun tag(k: String) = (tags[k] ?: 0f) >= 0.5f
        // Chats have their own pile.
        if (tag("chatshot")) return null
        val taken = java.time.Instant.ofEpochMilli(takenMs).atZone(zone).toLocalDate()
        fun at(date: LocalDate, days: Long) = date.plusDays(days).atStartOfDay(zone).toInstant().toEpochMilli()
        val latest = dates(text, taken).lastOrNull()
        val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH)
        fun dated(d: LocalDate) = d.format(fmt)
        fun age(days: Long) = if (days >= 60) "${days / 30} mo old" else "taken ${dated(taken)}"
        val old = java.time.temporal.ChronoUnit.DAYS.between(taken, java.time.LocalDate.now(zone))
        val travel =
            has(text, "boarding pass", "pnr", "e-ticket", "booking id", "admit one", "seat no", "passenger count", "boarding time", "check-in", "itinerary") ||
                (has(text, "gate") && has(text, "boarding", "flight", "seat", "terminal"))
        return when {
            has(text, "otp", "one time password", "verification code", "login code") && code.containsMatchIn(text) -> Useful(at(taken, 1), "Code", "taken ${dated(taken)}")
            travel || (tag("ticket") && has(text, "ticket", "journey", "train", "flight", "bus", "metro", "admission")) ->
                if (latest != null) Useful(at(maxOf(latest, taken), 2), "Ticket", "for ${dated(latest)}") else Useful(at(taken, 30), "Ticket", age(old))
            has(text, "paid to", "payment successful", "transaction successful", "transaction id", "upi transaction", "utr", "money sent", "sent rs", "payment to", "paid via", "amount paid") ->
                Useful(at(taken, 90), "Payment", age(old))
            has(text, "subtotal", "sub total", "gst", "gstin", "cgst", "invoice", "bill summary", "total amount", "grand total", "bill no", "cashier", "qty") ->
                Useful(at(taken, 180), "Receipt", age(old))
            tag("qr") && has(text, "metro", "scan", "pay", "ticket", "booking", "order", "passenger", "entry", "admit", "badge", "check-in", "tour") ->
                Useful(at(maxOf(latest ?: taken, taken), 30), "QR code", if (latest != null) "for ${dated(latest)}" else age(old))
            tag("menu") && price.findAll(text).count() >= 3 &&
                has(text, "menu", "paneer", "chicken", "dosa", "pizza", "coffee", "tea", "soda", "shake", "juice", "rice", "curry", "burger", "naan", "roti", "paratha", "biryani", "pasta", "salad", "sandwich", "beverages", "breakfast", "puri", "momos", "noodles", "dessert", "veg") ->
                Useful(at(taken, 7), "Menu", age(old))
            else -> null
        }
    }

    // ---- Sensitive -----------------------------------------------------------------------------

    private val aadhaar = Regex("""\b([2-9]\d{3})\s?(\d{4})\s?(\d{4})\b""")
    private val pan = Regex("""\b[A-Z]{3}[ABCFGHLJPT][A-Z]\s?\d{4}\s?[A-Z]\b""")
    private val card = Regex("""\b(?:\d{4}[ \-]?){3}\d{4}\b|\b\d{4}[ \-]?\d{6}[ \-]?\d{5}\b""")
    private val mrz = Regex("""P<[A-Z]{3}[A-Z<]{5,}""")
    private val ifsc = Regex("""\b[A-Z]{4}0[A-Z0-9]{6}\b""")
    private val account = Regex("""(?i)\b(a/c|acc(?:ount)?)\s*(no\.?|number)?\s*[:\-]?\s*\d{9,18}\b""")

    private val aadhaarWords = Regex("""(?i)gove[mr][a-z]* of|\b(dob|yob|male|female|vid)\b|year of birth|uida|aadha|unique [il1]dentification""")
    private val idCardLine = Regex("""(?i)\b(dob|yob|s/[o0]|d/[o0]|w/[o0]|enrol?ment no)\b|[x]{4,}\s?\d{4}""")

    /** An Aadhaar letter or card whose number OCR split or masked: the authority's name, or the word with card details. */
    private fun aadhaarCard(text: String) =
        has(text, "uidai") || Regex("""(?i)unique [il1]dentification authority""").containsMatchIn(text) ||
            (has(text, "aadhaar", "aadhar") && idCardLine.containsMatchIn(text))

    /** What sensitive details [text] shows: "Aadhaar", "PAN", "Card", "Passport", "Bank details". */
    fun sensitive(text: String): List<String> {
        val out = ArrayList<String>()
        if (aadhaar.findAll(text).any { verhoeff(it.groupValues.drop(1).joinToString("")) } && aadhaarWords.containsMatchIn(text)) out += "Aadhaar"
        if (has(text, "driving licence", "driving license", "authorization to drive") && idCardLine.containsMatchIn(text)) out += "Driving licence"
        if ("Aadhaar" !in out && "Driving licence" !in out && aadhaarCard(text)) out += "Aadhaar"
        if (pan.containsMatchIn(text) || has(text, "permanent account number", "income tax department")) out += "PAN"
        if (card.findAll(text).any { luhn(it.value.filter(Char::isDigit)) } && has(text, "visa", "mastercard", "rupay", "valid thru", "valid till", "cvv", "debit", "credit", "card")) out += "Card"
        if (mrz.containsMatchIn(text.uppercase().replace(" ", "")) || has(text, "passport no")) out += "Passport"
        if (account.containsMatchIn(text) && (ifsc.containsMatchIn(text) || has(text, "ifsc"))) out += "Bank details"
        return out
    }

    fun luhn(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        var sum = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
        }
        return sum % 10 == 0
    }

    private val vd =
        arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), intArrayOf(1, 2, 3, 4, 0, 6, 7, 8, 9, 5), intArrayOf(2, 3, 4, 0, 1, 7, 8, 9, 5, 6),
            intArrayOf(3, 4, 0, 1, 2, 8, 9, 5, 6, 7), intArrayOf(4, 0, 1, 2, 3, 9, 5, 6, 7, 8), intArrayOf(5, 9, 8, 7, 6, 0, 4, 3, 2, 1),
            intArrayOf(6, 5, 9, 8, 7, 1, 0, 4, 3, 2), intArrayOf(7, 6, 5, 9, 8, 2, 1, 0, 4, 3), intArrayOf(8, 7, 6, 5, 9, 3, 2, 1, 0, 4),
            intArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0),
        )
    private val vp =
        arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), intArrayOf(1, 5, 7, 6, 2, 8, 3, 0, 9, 4), intArrayOf(5, 8, 0, 3, 7, 9, 6, 1, 4, 2),
            intArrayOf(8, 9, 1, 6, 0, 4, 3, 5, 2, 7), intArrayOf(9, 4, 5, 3, 1, 2, 6, 8, 7, 0), intArrayOf(4, 2, 8, 6, 5, 7, 3, 9, 0, 1),
            intArrayOf(2, 7, 9, 3, 8, 0, 6, 4, 1, 5), intArrayOf(7, 0, 4, 6, 9, 1, 3, 2, 5, 8),
        )

    /** Aadhaar numbers end in a Verhoeff check digit; random 12-digit numbers rarely pass. */
    fun verhoeff(digits: String): Boolean {
        if (digits.length != 12 || digits.any { !it.isDigit() }) return false
        var c = 0
        digits.reversed().forEachIndexed { i, ch -> c = vd[c][vp[i % 8][ch - '0']] }
        return c == 0
    }
}
