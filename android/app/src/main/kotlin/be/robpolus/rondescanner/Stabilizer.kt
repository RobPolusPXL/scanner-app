package be.robpolus.rondescanner

/**
 * Combineert opeenvolgende beelden. Groen pas als twee beelden kort na elkaar hetzelfde geven,
 * zodat een half gelezen huisnummer (23 i.p.v. 230) geen foute ronde op het scherm zet.
 */
class Stabilizer(private val window: Long = 1500, private val doubts: Int = 3, private val byRound: Boolean = false) {
    private class Seen(val t: Long, val key: String, val round: String?, val sure: Boolean)
    private val recent = ArrayDeque<Seen>()

    /** Geeft null als dit beeld (nog) niets aan het scherm mag veranderen. */
    fun add(m: Match, now: Long): Match? {
        while (recent.isNotEmpty() && now - recent.first().t > window) recent.removeFirst()
        if (m.status == Status.NONE) return null
        val entry = m.entry ?: m.choices.singleOrNull()?.entry?.takeIf { m.blurry }
        // met byRound telt enkel de ronde: huisnummer 12 en 17 in dezelfde straat geven hetzelfde nummer op het scherm
        val key = if (byRound && entry != null) "${m.street?.key}|" else m.key
        recent.addLast(Seen(now, key, entry?.round, m.status == Status.SURE))
        val same = recent.filter { it.key == key && it.round == entry?.round }
        if (entry != null) {
            if (same.size < 2) return null
            return if (m.status == Status.SURE) m else Match(Status.SURE, m.street, m.number, entry, score = m.score)
        }
        // echte twijfel pas tonen als ze blijft: een paar keer hetzelfde, zonder zekere lezing van deze straat
        val streetSure = recent.any { it.sure && it.key.substringBefore('|') == m.street?.key }
        return if (same.size >= doubts && !streetSure) m else null
    }

    fun clear() = recent.clear()
}
