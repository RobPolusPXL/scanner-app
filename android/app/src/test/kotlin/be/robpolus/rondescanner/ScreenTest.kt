package be.robpolus.rondescanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration

/** Start het echte scherm en stuurt er gelezen adressen door, zonder camera. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenTest {
    private val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private val m = Matcher.fromJs(File("../../data/straten.js").readText())
    private fun text(id: Int) = a.findViewById<TextView>(id).text.toString()
    private fun frame(t: String, still: Long) {
        val r = m.analyze(t)
        a.onFrame(r, r.takeIf { it.status != Status.NONE }, t, 42, still)
    }
    private fun shot(name: String) {
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File("build/shots").mkdirs()
        File("build/shots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun zeker() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        val still = android.os.SystemClock.elapsedRealtime() - 300
        frame("Fam. Maes\nHeerbaan 320\n3580 Beringen", still)
        assertEquals("25", text(R.id.round))
        assertEquals("Heerbaan 320", text(R.id.street))
        assertTrue(text(R.id.stats), text(R.id.stats).contains("Gedrukt: lezen 42 ms · zeker na 0,30 s"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        shot("zeker")
        frame("Collegestraat 1", still + 100)
        assertEquals("36", text(R.id.round))
        assertTrue(text(R.id.stats).contains("(2)"))
    }

    @Test fun twijfelEnAantikken() {
        frame("Heerbaan\n3580 Beringen", 0)
        val box = a.findViewById<LinearLayout>(R.id.choices)
        assertEquals(2, box.childCount)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        shot("twijfel")
        (box.getChildAt(0) as Button).performClick()
        assertEquals("25", text(R.id.round))
        frame("Heerbaan\n3580 Beringen", 0)
        assertEquals("keuze blijft staan", "25", text(R.id.round))
        frame("Laakstraat 12", 0)
        assertEquals("28", text(R.id.round))
    }

    @Test fun verdwijntNaVierSeconden() {
        frame("Laakstraat 12", 0)
        frame("", 0)
        assertEquals("28", text(R.id.round))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        frame("", 0)
        assertEquals("", text(R.id.round))
    }

    @Test fun spraak() {
        a.heard(listOf("peter pap", "pater bellings"))
        assertEquals("32", text(R.id.round))
        a.findViewById<View>(R.id.mic).performClick() // vraagt toestemming, mag niet crashen
    }

    @Test fun handschriftEnGedruktLopenNietDoorElkaar() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        val a1 = m.analyze("Laakstraat 12"); val b = m.analyze("Eggestraat 3")
        a.onFrame(a1, a1, "", 120, 1, a.hand)
        assertEquals("28", text(R.id.round))
        assertTrue(text(R.id.sub).contains("handschrift"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        shot("handschrift")
        a.onFrame(b, b, "", 40, 1)
        assertEquals("eerste zekere lezing houdt voorrang", "28", text(R.id.round))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        a.onFrame(b, b, "", 40, 2)
        assertEquals("23", text(R.id.round))
    }

    @Test fun beeldWordtRechtopGedraaid() {
        val src = byteArrayOf(1, 2, 3, 4, 5, 6) // 3 breed, 2 hoog
        fun r(d: Int) = Frame.rotate(src, 3, 2, d).let { Triple(it.w, it.h, it.px.toList().map { b -> b.toInt() }) }
        assertEquals(Triple(2, 3, listOf(4, 1, 5, 2, 6, 3)), r(90))
        assertEquals(Triple(3, 2, listOf(6, 5, 4, 3, 2, 1)), r(180))
        assertEquals(Triple(2, 3, listOf(3, 6, 2, 5, 1, 4)), r(270))
    }
}
