package be.robpolus.rondescanner

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Grijsbeeld, rechtop. */
class Gray(val px: ByteArray, val w: Int, val h: Int) {
    operator fun get(x: Int, y: Int) = px[y * w + x].toInt() and 255
}

/**
 * Leest handgeschreven adressen op het toestel (PP-OCRv6: eerst de regels zoeken, dan elke regel lezen).
 * In plaats van vrij te lezen, scoort het hoe goed elke straat van de lijst bij het handschrift past.
 */
class Handwriting(det: ByteArray, rec: ByteArray, classes: String, private val matcher: Matcher, threads: Int = 4) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) }
    private val detector = env.createSession(det, options)
    private val reader = env.createSession(rec, options)
    private val classOf = classes.trim().split(' ').map { it.toInt() }.toIntArray()
    private val lexicon = Lexicon(matcher.streets)

    class Reading(val match: Match, val text: String, val strong: Boolean)

    fun read(img: Gray): Reading {
        val texts = ArrayList<String>()
        var best: Match? = null
        // de straat staat meestal op de voorlaatste regel: daar beginnen, en stoppen bij een zeker resultaat
        val lines = findLines(img).sortedBy { it.cy }.takeLast(8)
        val order = if (lines.size < 2) lines else listOf(lines[lines.size - 2]) + lines.dropLast(2).reversed() + lines.last()
        for (line in order) {
            val r = readLine(crop(img, line))
            texts += r.text
            var m = r.match
            if (m.status == Status.SURE) {
                val startCut = line.left < EDGE || lines.any { it !== line && abs(it.cy - line.cy) < line.h / 2 && it.cx < line.left }
                m = whole(m, startCut, line.right > img.w - EDGE)
                if (m.status == Status.SURE) return Reading(m, r.text, r.strong && !startCut)
            }
            if (m.status == Status.DOUBT && (best == null || m.score > best.score)) best = m
        }
        return Reading(best ?: Match(Status.NONE), texts.joinToString(" / "), false)
    }

    /** Valt een stuk van de regel buiten beeld, dan kan "Heidestraat 23" ook Muizenheidestraat 230 zijn: niet groen maken. */
    private fun whole(m: Match, startCut: Boolean, endCut: Boolean): Match {
        val street = m.street!!; val own = m.entry!!
        if (startCut) {
            val longer = tails.getValue(street).flatMap { st ->
                matcher.resolve(st, m.number).let { r -> (r.entry?.let(::listOf) ?: r.options).map { Choice(st, m.number, it) } }
            }.filter { it.entry?.round != own.round }
            if (longer.isNotEmpty()) return Match(Status.DOUBT, street, m.number, null, "Straat staat half in beeld",
                (listOf(Choice(street, m.number, own)) + longer).take(5), m.score)
        }
        if (endCut && street.split) return Match(Status.DOUBT, street, m.number, null, "Huisnummer staat half in beeld",
            (listOf(own) + street.entries).distinctBy { it.round }.map { Choice(street, m.number, it) }, m.score)
        return m
    }

    private val Street.split get() = entries.count { it.ranges.isNotEmpty() } > 1

    /** Per straat de langere straatnamen die erop eindigen; dubbele letters tellen als één (Heidevijversstraat, Vijverstraat). */
    private val tails: Map<Street, List<Street>> by lazy {
        fun key(st: Street) = Matcher.normalize(st.name).replace(" ", "").replace(Regex("(.)\\1"), "$1")
        val keys = matcher.streets.associateWith(::key)
        keys.mapValues { (st, k) -> keys.filter { it.key !== st && it.value.length > k.length && it.value.endsWith(k) }.keys.toList() }
    }

    // ---------- regels zoeken ----------
    class Line(val cx: Float, val cy: Float, val w: Float, val h: Float, val angle: Float) {
        val left get() = cx - cos(angle) * w / 2
        val right get() = cx + cos(angle) * w / 2
    }

    fun findLines(img: Gray): List<Line> {
        val f = DET_SIDE / max(img.w, img.h).toFloat()
        val w = max(1, (img.w * f / 32).roundToInt()) * 32
        val h = max(1, (img.h * f / 32).roundToInt()) * 32
        val small = resize(img, w, h)
        val buf = FloatBuffer.allocate(3 * w * h)
        for (c in 0 until 3) for (v in small) buf.put((v / 255f - MEAN[c]) / STD[c])
        buf.rewind()
        val map = OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, h.toLong(), w.toLong())).use { x ->
            detector.run(mapOf("x" to x)).use { r -> FloatArray(w * h).also { (r[0] as OnnxTensor).floatBuffer.get(it) } }
        }
        val sx = img.w / w.toFloat()
        val sy = img.h / h.toFloat()
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = ArrayList<Line>()
        for (s in map.indices) {
            if (seen[s] || map[s] < 0.3f) continue
            var n = 0
            var top = 0
            stack[top++] = s; seen[s] = true
            val pts = ArrayList<Int>()
            while (top > 0) {
                val p = stack[--top]; pts += p; n++
                val x = p % w; val y = p / w
                for (q in intArrayOf(if (x > 0) p - 1 else -1, if (x < w - 1) p + 1 else -1, if (y > 0) p - w else -1, if (y < h - 1) p + w else -1))
                    if (q >= 0 && !seen[q] && map[q] >= 0.3f) { seen[q] = true; stack[top++] = q }
            }
            if (n < 60) continue
            fit(pts, w)?.let { (cx, cy, lw, lh, a) -> out += Line(cx * sx, cy * sy, lw * sx, lh * sy, a) }
        }
        return out
    }

    /** Schuine rechthoek rond de gevonden pixels, iets ruimer zodat lussen en staarten erin vallen. */
    private fun fit(pts: List<Int>, w: Int): FloatArray? {
        var mx = 0.0; var my = 0.0
        for (p in pts) { mx += p % w; my += p / w }
        mx /= pts.size; my /= pts.size
        var xx = 0.0; var yy = 0.0; var xy = 0.0
        for (p in pts) { val dx = p % w - mx; val dy = p / w - my; xx += dx * dx; yy += dy * dy; xy += dx * dy }
        var a = 0.5 * atan2(2 * xy, xx - yy)
        if (abs(a) > Math.PI / 4) a = 0.0 // kort of opstaand vak: niet draaien
        val c = cos(a); val s = sin(a)
        var u0 = 1e9; var u1 = -1e9; var v0 = 1e9; var v1 = -1e9
        for (p in pts) {
            val dx = p % w - mx; val dy = p / w - my
            val u = dx * c + dy * s; val v = -dx * s + dy * c
            u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v)
        }
        val lw = u1 - u0 + 1; val lh = v1 - v0 + 1
        if (lw < lh) return null
        val grow = 1.5 * lw * lh / (lw + lh)
        val u = (u0 + u1) / 2; val v = (v0 + v1) / 2
        return floatArrayOf((mx + u * c - v * s).toFloat(), (my + u * s + v * c).toFloat(), (lw + grow).toFloat(), (lh + grow).toFloat(), a.toFloat())
    }

    // ---------- een regel lezen ----------
    class LineReading(val match: Match, val text: String, val strong: Boolean)

    /** Regel rechtgezet en geschaald naar 48 pixels hoog. */
    private fun crop(img: Gray, l: Line): Gray {
        val w = (H * l.w / l.h).roundToInt().coerceIn(48, 1200)
        val out = ByteArray(w * H)
        val c = cos(l.angle); val s = sin(l.angle)
        val kx = l.w / w; val ky = l.h / H
        // bij verkleinen meerdere punten per pixel middelen, anders breken dunne pennenstreken
        val n = max(1, max(kx, ky).roundToInt()).coerceAtMost(4)
        for (y in 0 until H) for (x in 0 until w) {
            var sum = 0f
            for (j in 0 until n) for (i in 0 until n) {
                val u = (x + (i + 0.5f) / n) * kx - l.w / 2
                val v = (y + (j + 0.5f) / n) * ky - l.h / 2
                sum += sample(img, l.cx + u * c - v * s, l.cy + u * s + v * c)
            }
            out[y * w + x] = (sum / (n * n)).toInt().toByte()
        }
        return Gray(out, w, H)
    }

    private fun sample(g: Gray, fx: Float, fy: Float): Float {
        val x = fx.coerceIn(0f, g.w - 1.001f); val y = fy.coerceIn(0f, g.h - 1.001f)
        val x0 = x.toInt(); val y0 = y.toInt(); val dx = x - x0; val dy = y - y0
        val x1 = min(x0 + 1, g.w - 1); val y1 = min(y0 + 1, g.h - 1)
        return (g[x0, y0] * (1 - dx) + g[x1, y0] * dx) * (1 - dy) + (g[x0, y1] * (1 - dx) + g[x1, y1] * dx) * dy
    }

    private fun resize(g: Gray, w: Int, h: Int): FloatArray {
        val kx = g.w / w.toFloat(); val ky = g.h / h.toFloat()
        return FloatArray(w * h) { sample(g, (it % w + 0.5f) * kx - 0.5f, (it / w + 0.5f) * ky - 0.5f) }
    }

    fun readLine(line: Gray): LineReading {
        val buf = FloatBuffer.allocate(3 * line.w * line.h)
        repeat(3) { for (b in line.px) buf.put(((b.toInt() and 255) / 255f - 0.5f) / 0.5f) }
        buf.rewind()
        val probs: FloatArray
        val steps: Int
        OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, line.h.toLong(), line.w.toLong())).use { x ->
            reader.run(mapOf("x" to x)).use { r ->
                val t = r[0] as OnnxTensor
                steps = t.info.shape[1].toInt()
                probs = FloatArray(steps * classOf.size).also { t.floatBuffer.get(it) }
            }
        }
        // hoofdletters, kleine letters en accenten samentellen: 0-25 = A-Z, 26-35 = cijfers, 36 = spatie, 37 = niets/leesteken
        val p = Array(steps) { t ->
            FloatArray(38).also { row ->
                var sum = 0f
                for (k in classOf.indices) { val v = probs[t * classOf.size + k]; row[classOf[k]] += v; sum += v }
                row[37] = max(0f, 1 - sum)
            }
        }
        val text = greedy(p, 0)
        val hits = lexicon.rank(p)
        val top = hits.firstOrNull()?.takeIf { it.cost < DOUBT_COST } ?: return LineReading(Match(Status.NONE), text, false)

        val (number, certain) = houseNumber(p, top.end)
        val res = matcher.resolve(top.street, number)
        val rivals = hits.drop(1).filter {
            it.cost - top.cost < GAP && (res.entry == null || matcher.resolve(it.street, number).entry?.round != res.entry.round)
        }
        val split = top.street.split
        val score = 1 - top.cost / 4.0
        fun doubt(reason: String, choices: List<Choice>) = LineReading(Match(Status.DOUBT, top.street, number, null, reason, choices, score), text, false)
        fun options(h: Hit) = matcher.resolve(h.street, number).let { r -> (r.entry?.let(::listOf) ?: r.options).map { Choice(h.street, number, it) } }

        return when {
            rivals.isNotEmpty() -> doubt("Handschrift lijkt op meerdere straten", (listOf(top) + rivals).flatMap(::options).take(5))
            res.entry == null -> doubt(res.reason, options(top))
            top.cost > SURE_COST -> doubt("Handschrift niet zeker gelezen", options(top))
            split && !certain -> doubt("Huisnummer niet zeker gelezen",
                (listOf(res.entry) + top.street.entries).distinctBy { it.round }.map { Choice(top.street, number, it) })
            else -> LineReading(Match(Status.SURE, top.street, number, res.entry, score = score), text,
                // zonder splitsing doet het huisnummer er niet toe, dan volstaat één duidelijk beeld
                !split && top.cost < STRONG_COST && hits.drop(1).none {
                    it.cost - top.cost < STRONG_GAP && matcher.resolve(it.street, number).entry?.round != res.entry.round
                })
        }
    }

    private fun greedy(p: Array<FloatArray>, from: Int): String {
        val sb = StringBuilder()
        var prev = -1
        for (t in from until p.size) {
            val k = argmax(p[t])
            if (k != prev && k < 37) sb.append(SYMBOLS[k])
            prev = k
        }
        return sb.toString().trim().replace(Regex(" +"), " ")
    }

    /** Eerste getal na de straatnaam, en of elk cijfer duidelijk was. */
    private fun houseNumber(p: Array<FloatArray>, from: Int): Pair<Int?, Boolean> {
        val digits = StringBuilder()
        var sure = true
        var prev = -1
        for (t in from until p.size) {
            val k = argmax(p[t])
            if (k != prev && k < 36) {
                if (k >= 26) {
                    digits.append(k - 26)
                    var peak = 0f
                    var u = t
                    while (u < p.size && argmax(p[u]) == k) peak = max(peak, p[u++][k])
                    if (peak < 0.7f) sure = false
                } else {
                    val like = LOOKALIKE[SYMBOLS[k]]
                    if (digits.isEmpty()) {
                        if (like != null) { digits.append(like); sure = false }
                    } else {
                        // "12A" en "12 bus 3" stoppen hier; "1O" of "l2" is wellicht een cijfer
                        if (like != null) sure = false
                        break
                    }
                }
            } else if (k == 36 && digits.isNotEmpty() && prev != 36) break
            prev = k
        }
        val n = digits.toString().take(4).toIntOrNull()?.takeIf { it in 1..999 }
        return n to (n != null && sure)
    }

    private fun argmax(a: FloatArray): Int { var b = 0; for (i in 1 until a.size) if (a[i] > a[b]) b = i; return b }

    override fun close() { detector.close(); reader.close() }

    // ---------- straten scoren ----------
    class Hit(val street: Street, val cost: Float, val end: Int)

    private class Lexicon(streets: List<Street>) {
        private class Word(val street: Street, val codes: IntArray)
        private val words = streets.flatMap { st -> spellings(st.name).map { Word(st, codes(it)) } }.filter { it.codes.size in 3..40 }

        /** Kost per letter om de straat in het handschrift te leggen: 0 = perfect. Beste eerst. */
        fun rank(p: Array<FloatArray>): List<Hit> {
            val n = p.size
            val cost = FloatArray(n * 37)
            val top = IntArray(n)
            for (t in 0 until n) {
                val row = p[t]
                val blank = row[36] + row[37] // spaties tellen niet mee
                var hi = blank; top[t] = 36
                for (k in 0 until 36) if (row[k] > hi) { hi = row[k]; top[t] = k }
                val l = ln(hi + EPS)
                for (k in 0 until 37) cost[t * 37 + k] = min(8f, l - ln((if (k == 36) blank else row[k]) + EPS))
            }
            // tekst vóór de straat kost, en letters tussen de straat en het huisnummer ook
            val before = FloatArray(n + 1)
            val after = FloatArray(n + 1)
            fun new(t: Int) = top[t] < 36 && (t == 0 || top[t] != top[t - 1])
            for (t in 0 until n) before[t + 1] = before[t] + if (new(t)) EXTRA else 0f
            for (t in n - 1 downTo 0) after[t] = if (new(t) && top[t] >= 26) 0f else after[t + 1] + if (new(t)) EXTRA else 0f

            val best = HashMap<Street, Hit>()
            val d = FloatArray(82)
            for (w in words) {
                val c = w.codes
                if (c.size > n) continue
                val states = 2 * c.size + 1
                java.util.Arrays.fill(d, 0, states, INF)
                var low = INF; var end = n
                for (t in 0 until n) {
                    val o = t * 37
                    for (s in states - 1 downTo 1) {
                        var m = min(d[s], d[s - 1])
                        if (s and 1 == 1) {
                            if (s == 1) m = min(m, before[t]) else if (c[s / 2] != c[s / 2 - 1]) m = min(m, d[s - 2])
                            d[s] = m + cost[o + c[s / 2]]
                        } else d[s] = m + cost[o + 36]
                    }
                    val e = d[states - 2] + after[t + 1]
                    if (e < low) { low = e; end = t + 1 }
                }
                val v = low / c.size
                val cur = best[w.street]
                if (cur == null || v < cur.cost) best[w.street] = Hit(w.street, v, end)
            }
            return best.values.sortedBy { it.cost }.take(6)
        }

        private fun codes(s: String) = Matcher.normalize(s).replace(" ", "").map { if (it.isDigit()) 26 + (it - '0') else it - 'A' }.toIntArray()

        /** Ook de afkortingen die mensen schrijven: Laakstr., Heppense stwg, St.-Jorisstr., Burg. Heymansplein */
        private fun spellings(name: String): Set<String> {
            val n = Matcher.normalize(name)
            val out = linkedSetOf(n)
            for ((long, short) in ENDINGS) if (n.endsWith(long)) for (s in short) (n.removeSuffix(long) + s).let { if (it.length >= 5) out += it }
            for ((long, short) in STARTS) for (x in out.toList()) if (x.startsWith(long)) for (s in short) out += s + x.removePrefix(long)
            for (a in Matcher.aliases(name)) { out += a; for ((long, short) in ENDINGS) if (a.endsWith(long)) for (s in short) (a.removeSuffix(long) + s).let { if (it.length >= 5) out += it } }
            return out
        }

        companion object {
            private const val EPS = 1e-7f
            private const val EXTRA = 2f
            private const val INF = 1e9f
            private val ENDINGS = listOf("STRAAT" to listOf("STR"), "STEENWEG" to listOf("STWG", "STW", "STEENW"), "LAAN" to listOf("LN"))
            private val STARTS = listOf("SINT " to listOf("ST "))
        }
    }

    companion object {
        private const val H = 48
        private const val DET_SIDE = 640f
        private const val STRONG_COST = 0.6f // één beeld volstaat
        private const val STRONG_GAP = 0.6f // en geen straat met een andere ronde komt dichtbij
        private const val EDGE = 4f // beeldpunten van de rand: regel loopt door buiten beeld
        private const val SURE_COST = 1.2f
        private const val DOUBT_COST = 1.8f
        private const val GAP = 0.3f
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        private const val SYMBOLS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 "
        private val LOOKALIKE = mapOf('I' to '1', 'L' to '1', 'O' to '0', 'S' to '5', 'Z' to '2', 'B' to '8', 'G' to '6')
    }
}
