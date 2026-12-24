package be.robpolus.rondescanner

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MatcherTest {
    private val m = Matcher.fromJs(File("../../data/straten.js").readText())

    /** Leest de gevallen rechtstreeks uit de test van de webapp, zodat beide versies hetzelfde moeten doen. */
    private fun cases(from: String, to: String): List<Triple<String, String, String?>> {
        val js = File("../../test/match.test.js").readText().substringAfter(from).substringBefore(to)
        return Regex("""^\s*\['(.*?)', '([a-z-]+)', (?:'([^']+)'|null)\]""", RegexOption.MULTILINE).findAll(js)
            .map { Triple(it.groupValues[1].replace("\\n", "\n"), it.groupValues[2], it.groupValues[3].ifEmpty { null }) }.toList()
    }

    private fun check(list: List<Triple<String, String, String?>>, voice: Boolean) {
        val wrong = list.mapNotNull { (text, status, round) ->
            val r = m.analyze(text, voice)
            val ok = if (status == "none-or-doubt") r.status != Status.SURE else r.status.name.lowercase() == status
            if (ok && (round == null || r.entry?.round == round)) null else "$text -> ${r.status} ${r.entry?.round} (verwacht $status $round)"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun lijst() = assertEquals(569, m.streets.size)
    @Test fun camera() = cases("const cases = [", "\n];").let { assertEquals(36, it.size); check(it, false) }
    @Test fun spraak() = cases("const voice = [", "\n];").let { assertEquals(17, it.size); check(it, true) }

    @Test fun elkeStraatVindtZichzelf() {
        for (st in m.streets) {
            val r = m.analyze(st.name + " 1\n3580 Beringen")
            assertEquals(st.name, st.key, r.street?.key)
        }
    }

    @Test fun groenPasNaTweeGelijkeBeelden() {
        val s = Stabilizer()
        assertNull(s.add(m.analyze("Heerbaan 32\n3580 Beringen"), 0))   // half gelezen: 38
        assertNull(s.add(m.analyze("Heerbaan 320\n3580 Beringen"), 80))
        assertEquals("Res-025", s.add(m.analyze("Heerbaan 320\n3580 Beringen"), 160)?.entry?.round)
    }

    @Test fun twijfelVervangtZekereLezingNiet() {
        val s = Stabilizer()
        repeat(2) { s.add(m.analyze("Heerbaan 320"), it * 80L) }
        repeat(5) { assertNull(s.add(m.analyze("Heerbaan"), 200 + it * 80L)) }
    }
}
