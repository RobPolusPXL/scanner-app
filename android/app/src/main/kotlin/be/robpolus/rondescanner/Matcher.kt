package be.robpolus.rondescanner

import java.text.Normalizer

// Zelfde logica als js/match.js van de webapp: gelezen tekst -> straat + huisnummer -> ronde.

class Range(val lo: Int, val hi: Int, val parity: Int?)
class Entry(val round: String, val ranges: List<Range>, val rangeText: String, val note: String) {
    /** Res-021 -> "21", Rbu-901 -> "901" */
    val short: String get() = Regex("(\\d+)$").find(round)?.value?.toInt()?.toString() ?: round
}
class Street(val key: String, val name: String, val display: String, val entries: MutableList<Entry> = mutableListOf()) {
    val stem = key.replace(Matcher.SUFFIX, "")
    val names = listOf(key) + Matcher.aliases(name)
}
class Resolved(val entry: Entry?, val options: List<Entry> = emptyList(), val reason: String = "")
class Choice(val street: Street, val number: Int?, val entry: Entry?)

enum class Status { NONE, DOUBT, SURE }
class Match(
    val status: Status,
    val street: Street? = null,
    val number: Int? = null,
    val entry: Entry? = null,
    val reason: String = "",
    val choices: List<Choice> = emptyList(),
    val score: Double = 0.0,
    val blurry: Boolean = false, // twijfel enkel omdat de naam niet scherp gelezen is
) {
    val key: String get() = "${street?.key}|$number"
}

class Matcher(raw: String) {
    val streets: List<Street> = parseList(raw)

    private class Parsed(val cand: String, val tails: List<String>, val number: Int?)
    private class Scored(val street: Street, val score: Double, val number: Int?)

    fun analyze(input: String, voice: Boolean = false): Match {
        val text = if (voice) wordsToDigits(input) else input
        val best = LinkedHashMap<String, Scored>()
        for (line in text.split('\n')) {
            val p = parseLine(line) ?: continue
            for (st in streets) {
                val s = score(p, st, voice)
                if (s < MIN_SCORE - 0.1) continue
                val cur = best[st.key]
                if (cur == null || s > cur.score || (s == cur.score && cur.number == null && p.number != null))
                    best[st.key] = Scored(st, s, p.number)
            }
        }
        val ranked = best.values.sortedByDescending { it.score }
        val top = ranked.firstOrNull()?.takeIf { it.score >= MIN_SCORE } ?: return Match(Status.NONE)
        val postcodes = findPostcodes(text)
        val other = if (postcodes.isNotEmpty() && postcodes.none { it.second }) postcodes[0].first else null

        val res = resolve(top.street, top.number)
        // rivalen met dezelfde ronde maken geen verschil (Hemelstraat / Hemelboomstraat)
        val rivals = ranked.drop(1).filter {
            it.score >= MIN_SCORE && top.score - it.score < GAP &&
                (res.entry == null || resolve(it.street, it.number).entry?.round != res.entry.round)
        }
        fun doubt(reason: String, choices: List<Choice>, blurry: Boolean = false) =
            Match(Status.DOUBT, top.street, top.number, null, reason, choices, top.score, blurry)

        if (rivals.isNotEmpty()) return doubt("Straatnaam lijkt op meerdere straten",
            (listOf(top) + rivals).take(if (voice) 6 else 4).flatMap { m ->
                val r = resolve(m.street, m.number)
                if (r.entry != null) listOf(Choice(m.street, m.number, r.entry)) else r.options.map { Choice(m.street, m.number, it) }
            }.take(6))
        if (res.entry == null) return doubt(res.reason, res.options.map { Choice(top.street, top.number, it) })
        val single = listOf(Choice(top.street, top.number, res.entry))
        if (other != null) return doubt("Postcode $other is niet Beringen", single)
        if (top.score < (if (voice) 0.8 else SURE_SCORE)) return doubt("Straatnaam niet scherp gelezen", single, blurry = true)
        return Match(Status.SURE, top.street, top.number, res.entry, score = top.score)
    }

    private fun parseLine(line: String): Parsed? {
        val tokens = normalize(line).split(' ').filter { it.isNotEmpty() }
        val alpha = ArrayList<String>()
        var number: Int? = null
        for ((i, t) in tokens.withIndex()) {
            if (t[0].isDigit()) {
                if (alpha.isEmpty()) continue // getal vóór de straat, bv. postcode
                number = t.takeWhile { it.isDigit() }.take(4).toInt()
                break
            }
            alpha += when {
                t in ABBR && !(t == "ST" && i > 0) -> ABBR.getValue(t)
                t.length > 4 && t.endsWith("STR") -> t + "AAT"
                t.length > 5 && t.endsWith("STWG") -> t.dropLast(4) + "STEENWEG"
                else -> t
            }
        }
        if (tokens.isNotEmpty() && POSTCODE.matches(tokens[0]) && number == null) return null
        if (number != null && number >= 1000) number = null // onmogelijk huisnummer: straat wel houden
        val cand = alpha.joinToString("")
        if (cand.length < 4) return null
        return Parsed(cand, (1 until alpha.size).map { alpha.drop(it).joinToString("") }, number)
    }

    private fun score(p: Parsed, st: Street, voice: Boolean): Double {
        val key = st.key
        var s = st.names.maxOf { sim(p.cand, it) }
        // extra tekst vóór de straat op dezelfde regel telt iets minder
        for (t in p.tails) if (t.length >= 4) for (n in st.names) s = maxOf(s, sim(t, n) - 0.12)
        if (voice) {
            val cs = p.cand.replace(SUFFIX, "")
            if (st.stem.length >= 3 && cs == st.stem) s = maxOf(s, 0.95)
            else if (cs.length >= 4 && key.startsWith(cs)) s = maxOf(s, 0.9)
            if (cs.length >= 4 && st.stem.length >= 4) s = maxOf(s, sim(cs, st.stem) - 0.04)
        }
        return s
    }

    private fun findPostcodes(text: String): List<Pair<String, Boolean>> {
        val t = normalize(text).split(' ')
        return t.indices.filter { i ->
            Regex("[1-9]\\d{3}").matches(t[i]) && i + 1 < t.size && Regex("[A-Z]{3,}.*").matches(t[i + 1])
        }.map { i -> t[i] to (t[i] in POSTCODES || PLACES.any { sim(t[i + 1], it) >= 0.75 }) }
    }

    fun resolve(street: Street, number: Int?): Resolved {
        val whole = street.entries.firstOrNull { it.ranges.isEmpty() }
        val ranged = street.entries.filter { it.ranges.isNotEmpty() }
        val all = ranged.distinctBy { it.round }
        if (ranged.isEmpty()) return Resolved(whole)
        if (number == null) return when {
            whole != null -> Resolved(whole)
            all.size == 1 -> Resolved(all[0])
            else -> Resolved(null, all, "Gesplitste straat: huisnummer niet gelezen")
        }
        // vaste uitzondering (nr 7 = postkantoor) eerst
        ranged.firstOrNull { e -> e.note.isNotEmpty() && e.ranges.any { it.lo == it.hi && it.lo == number } }?.let { return Resolved(it) }
        fun hits(strict: Boolean) = ranged.filter { e ->
            e.ranges.any { number in it.lo..it.hi && (!strict || it.parity == null || number % 2 == it.parity) }
        }.distinctBy { it.round }
        val strict = hits(true)
        if (strict.size == 1) return Resolved(strict[0])
        if (strict.size > 1) return Resolved(null, strict, "Nummer past in meerdere reeksen")
        if (whole != null) return Resolved(whole)
        val loose = hits(false)
        if (loose.size == 1) return Resolved(null, loose, "Nummer $number valt niet exact in een reeks")
        return Resolved(null, all, "Nummer $number staat in geen enkele reeks")
    }

    companion object {
        // 3580 Beringen, 3581 Beverlo, 3582 Koersel, 3583 Paal; 3520 Zonhoven = testdata
        private val POSTCODES = setOf("3580", "3581", "3582", "3583", "3520")
        private val PLACES = listOf("BERINGEN", "BEVERLO", "KOERSEL", "PAAL", "ZONHOVEN")
        private const val MIN_SCORE = 0.72
        private const val SURE_SCORE = 0.86
        private const val GAP = 0.06
        private val POSTCODE = Regex("\\d{4}")
        val SUFFIX = Regex("(STEENWEG|STRAAT|LAAN|WEG|PLEIN|DREEF|PAD|STEEG|PARK|DIJK|WIJK|KAAI)$")
        private val ABBR = mapOf("STR" to "STRAAT", "STWG" to "STEENWEG", "STEENWG" to "STEENWEG", "LN" to "LAAN", "PL" to "PLEIN", "ST" to "SINT")
        private val MARKS = Regex("\\p{Mn}+")
        private val LETTER_DIGIT = Regex("([A-Z])(\\d)")
        private val OTHER = Regex("[^A-Z0-9]+")

        fun normalize(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(MARKS, "").uppercase().replace(LETTER_DIGIT, "$1 $2").replace(OTHER, " ").trim()

        /** Haalt de lijst tussen de backticks uit data/straten.js. */
        fun fromJs(js: String) = Matcher(js.substring(js.indexOf('`') + 1, js.lastIndexOf('`')))

        // afgekorte voornamen van straten zoals op enveloppen: "Burg. Heymansplein", "O.L.Vrouwenstraat"
        private val STARTS = mapOf(
            "BURGEMEESTER " to listOf("BURG", "BURGEM", "BGM"),
            "PASTOOR " to listOf("PAST"),
            "PATER " to listOf("P"),
            "ONZE LIEVE VROUW" to listOf("ONZELIEVEVROUWEN", "OLVROUW", "OLVROUWEN", "OLV"),
        )

        /** Andere schrijfwijzen van een straat, zonder spaties. */
        fun aliases(name: String): List<String> {
            val n = normalize(name)
            val (long, short) = STARTS.entries.firstOrNull { n.startsWith(it.key) } ?: return emptyList()
            return short.map { it + n.removePrefix(long).replace(" ", "") }
        }

        private fun parseList(raw: String): List<Street> {
            val map = LinkedHashMap<String, Street>()
            for (line in raw.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
                val f = line.split('|')
                val key = normalize(f[1]).replace(" ", "")
                val display = f[1].lowercase().replace(Regex("(^|[\\s-])([a-z])")) { it.value.uppercase() }
                val rangeText = f.getOrElse(2) { "" }
                val ranges = if (rangeText.isEmpty()) emptyList() else rangeText.split('/').map { part ->
                    val (a, b) = part.split('-').map { it.trim().toInt() }
                    Range(minOf(a, b), maxOf(a, b), if (a != b && a % 2 == b % 2) a % 2 else null)
                }
                map.getOrPut(key) { Street(key, f[1], display) }.entries +=
                    Entry(if (f[0].all { it.isDigit() }) "Res-${f[0]}" else f[0], ranges, rangeText, f.getOrElse(3) { "" })
            }
            return map.values.toList()
        }

        fun sim(a: String, b: String): Double {
            if (a == b) return 1.0
            if (a.isEmpty() || b.isEmpty()) return 0.0
            var prev = IntArray(b.length + 1) { it }
            var cur = IntArray(b.length + 1)
            for (i in 1..a.length) {
                cur[0] = i
                for (j in 1..b.length)
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                val t = prev; prev = cur; cur = t
            }
            return 1 - prev[b.length].toDouble() / maxOf(a.length, b.length)
        }

        private val UNITS = mapOf("EEN" to 1, "TWEE" to 2, "DRIE" to 3, "VIER" to 4, "VIJF" to 5, "ZES" to 6, "ZEVEN" to 7, "ACHT" to 8, "NEGEN" to 9)
        private val TEENS = mapOf("TIEN" to 10, "ELF" to 11, "TWAALF" to 12, "DERTIEN" to 13, "VEERTIEN" to 14, "VIJFTIEN" to 15, "ZESTIEN" to 16, "ZEVENTIEN" to 17, "ACHTTIEN" to 18, "NEGENTIEN" to 19)
        private val TENS = mapOf("TWINTIG" to 20, "DERTIG" to 30, "VEERTIG" to 40, "VIJFTIG" to 50, "ZESTIG" to 60, "ZEVENTIG" to 70, "TACHTIG" to 80, "NEGENTIG" to 90)
        private val COMPOUND = Regex("(${UNITS.keys.joinToString("|")})EN(${TENS.keys.joinToString("|")})")
        private val FILLER = setOf("NUMMER", "NR", "HUISNUMMER", "UH", "EH", "EUH", "DE", "HET")

        private fun small(w: String): Int? = TEENS[w] ?: TENS[w] ?: UNITS[w]
            ?: COMPOUND.matchEntire(w)?.let { UNITS.getValue(it.groupValues[1]) + TENS.getValue(it.groupValues[2]) }

        private fun numberWord(w: String): Int? {
            val i = w.indexOf("HONDERD")
            if (i < 0) return small(w)
            val h = if (i == 0) 1 else small(w.take(i)) ?: return null
            if (h > 9) return null
            val post = w.drop(i + 7)
            if (post.isEmpty()) return h * 100
            return (small(post) ?: small(post.removePrefix("EN")))?.let { h * 100 + it }
        }

        /** "Heerbaan honderd vijfenveertig" -> "HEERBAAN 145" */
        fun wordsToDigits(text: String): String {
            val t = normalize(text).split(' ').filter { it.isNotEmpty() && it !in FILLER }
            val out = ArrayList<String>()
            var i = 0
            while (i < t.size) {
                val hit = (minOf(t.size, i + 3) downTo i + 1).firstNotNullOfOrNull { j ->
                    numberWord(t.subList(i, j).joinToString(""))?.let { n -> if (i == 0 && j == 1 && t[0] == "EEN") null else n to j }
                }
                if (hit != null) { out += hit.first.toString(); i = hit.second } else out += t[i++]
            }
            return out.joinToString(" ")
        }
    }
}
