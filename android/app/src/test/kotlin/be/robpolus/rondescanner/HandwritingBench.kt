package be.robpolus.rondescanner

import org.junit.Assume
import org.junit.Test
import java.io.File

/** Meet het lezen van handschrift op een map met grijsbeelden (PGM): -Dkaarten=/pad (met lijst.tsv: bestand, straat, nummer, ronde). */
class HandwritingBench {
    @Test fun kaarten() {
        val dir = File(System.getProperty("kaarten") ?: "/bestaat-niet")
        Assume.assumeTrue(dir.exists())
        val own = File(dir, "straten.js") // een map kan een eigen lijst meebrengen
        val m = Matcher.fromJs((if (own.exists()) own else File("../../data/straten.js")).readText())
        val a = File("src/main/assets")
        val hw = Handwriting(File(a, "det.onnx").readBytes(), File(a, "rec.onnx").readBytes(), File(a, "rec_classes.txt").readText(), m, 2)
        val out = File(dir, "uit.tsv").printWriter()
        for (row in File(dir, "lijst.tsv").readLines()) {
            val f = row.split('\t')
            val g = pgm(File(dir, f[0]))
            val t = System.nanoTime()
            val r = hw.read(g)
            val ms = (System.nanoTime() - t) / 1000000
            val x = r.match
            val ok = when { x.status == Status.SURE -> if (x.entry!!.round == f.getOrNull(3)) "JUIST" else "FOUT"
                x.choices.any { it.entry?.round == f.getOrNull(3) } -> "KEUZE"; else -> x.status.name }
            out.println(listOf(ok, ms, r.strong, row, "${x.street?.display} ${x.number} ${x.entry?.round} ${"%.2f".format(x.score)}", r.text, x.reason).joinToString("\t"))
        }
        out.close()
    }

    private fun pgm(file: File): Gray {
        val b = file.readBytes()
        val head = String(b, 0, 40, Charsets.ISO_8859_1).split('\n') // P5, breedte hoogte, 255
        val (w, h) = head[1].split(' ').map { it.toInt() }
        return Gray(b.copyOfRange(b.size - w * h, b.size), w, h)
    }
}
