package be.robpolus.rondescanner

import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class MainActivity : ComponentActivity() {
    private val matcher by lazy { Matcher.fromJs(assets.open("straten.js").bufferedReader().readText()) }
    private val stabilizer = Stabilizer()
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val worker = Executors.newSingleThreadExecutor()

    // handschrift draait apart, zodat gedrukte post er niet op moet wachten
    private val hwWorker = Executors.newSingleThreadExecutor()
    private val hwBusy = AtomicBoolean(false)
    private class Shot(val cut: Frame.Cut, val still: Long)
    private val nextShot = AtomicReference<Shot?>() // laatste stille beeld zonder gedrukt adres
    private val hwStabilizer = Stabilizer(window = 4000, doubts = 2, byRound = true)
    private val handwriting by lazy {
        fun bytes(name: String) = assets.open(name).use { it.readBytes() }
        Handwriting(bytes("det.onnx"), bytes("rec.onnx"), String(bytes("rec_classes.txt")), matcher)
    }

    private fun <T : View> v(id: Int): T = findViewById(id)
    private lateinit var speech: Speech

    private var shownKey = ""
    private var lastHit = 0L
    private var pinned = false // zelf aangetikte keuze: niet door twijfel laten vervangen

    // meting
    private var lastGrid: IntArray? = null
    private var stillSince = 0L     // sinds wanneer de brief stil ligt
    private var countedStill = -1L  // voor welke brief er al geteld is
    private var lastRead = 0L
    internal val print = Meter("Gedrukt")
    internal val hand = Meter("Handschrift")

    internal class Meter(val name: String) {
        var readMs = 0L
        var text = ""
        var sureAt = -10_000L // laatste zekere lezing: even voorrang op de andere lezer
        val times = ArrayList<Long>()
    }

    private val askCamera = registerForActivityResult(RequestPermission()) { ok ->
        if (ok) startCamera() else show(GREY, "Camera niet toegestaan", sub = "Sta de camera toe bij de app-instellingen")
    }
    private val askMic = registerForActivityResult(RequestPermission()) { ok -> if (ok) startSpeech() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reportCrashes()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.main)
        ViewCompat.setOnApplyWindowInsetsListener(v(R.id.root)) { view, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        v<View>(R.id.camBox).addOnLayoutChangeListener { box, l, t, r, b, _, _, _, _ ->
            val mx = ((r - l) * Frame.MARGIN_X).toInt()
            val my = ((b - t) * Frame.MARGIN_Y).toInt()
            val guide = v<View>(R.id.guide)
            val lp = guide.layoutParams as FrameLayout.LayoutParams
            if (lp.leftMargin != mx || lp.topMargin != my) {
                lp.setMargins(mx, my, mx, my)
                box.post { guide.layoutParams = lp }
            }
        }
        speech = Speech(this, matcher.streets.map { it.display }, ::heard, { v<TextView>(R.id.sub).text = it }) {
            v<Button>(R.id.mic).text = "Spreek"
            shownKey = ""
        }
        v<Button>(R.id.mic).setOnClickListener {
            if (speech.active) speech.stop()
            else if (checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) startSpeech()
            else askMic.launch(RECORD_AUDIO)
        }
        v<View>(R.id.stats).setOnClickListener { print.times.clear(); hand.times.clear(); stats() }
        idle()
        stats()
        if (checkSelfPermission(CAMERA) == PERMISSION_GRANTED) startCamera() else askCamera.launch(CAMERA)
    }

    /** Bewaart een crash en toont hem bij de volgende start, zodat de oorzaak te lezen is. */
    private fun reportCrashes() {
        val file = java.io.File(filesDir, "crash.txt")
        if (file.exists()) {
            val text = file.readText()
            file.delete()
            android.app.AlertDialog.Builder(this).setTitle("De app is vorige keer gecrasht").setMessage(text)
                .setPositiveButton("Sluiten", null).show()
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { file.writeText(Log.getStackTraceString(e).take(3000)) }
            previous?.uncaughtException(thread, e)
        }
    }

    override fun onPause() { super.onPause(); speech.stop() }
    override fun onDestroy() { super.onDestroy(); worker.shutdown(); hwWorker.shutdown() }

    // ---------- camera ----------
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val view = v<PreviewView>(R.id.preview)
            view.post {
                try {
                    val provider = future.get()
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                            ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                        .build().also { it.setAnalyzer(worker, ::analyze) }
                    val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis)
                    view.viewPort?.let { group.setViewPort(it) } // zelfde uitsnede als op het scherm
                    val cam = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                    provider.unbindAll()
                    provider.bindToLifecycle(this, cam, group.build())
                } catch (e: Exception) {
                    Log.e(TAG, "camera", e)
                    show(GREY, "Camera start niet", sub = e.message ?: "")
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(proxy: ImageProxy) {
        val t0 = SystemClock.elapsedRealtime()
        if (hwBusy.get() && t0 - lastRead < 150) return proxy.close() // rekenkracht laten voor het handschrift
        lastRead = t0
        val cut = try { Frame.cut(proxy) } finally { proxy.close() }
        if (lastGrid?.let { Frame.difference(it, cut.grid) > MOTION } != false) stillSince = t0
        lastGrid = cut.grid
        val still = stillSince
        // het volgende beeld komt pas als deze herkenning klaar is
        val text = try { com.google.android.gms.tasks.Tasks.await(recognizer.process(cut.image)) } catch (e: Exception) {
            Log.e(TAG, "herkenning", e); return
        }
        val lines = text.textBlocks.flatMap { it.lines }.joinToString("\n") { it.text }
        val match = matcher.analyze(lines)
        val now = SystemClock.elapsedRealtime()
        val stable = stabilizer.add(match, now)
        runOnUiThread { if (!isDestroyed) onFrame(match, stable, lines, now - t0, still) }
        // geen gedrukt adres gevonden en het beeld beweegt niet: probeer handschrift
        if (match.status == Status.SURE || still == t0 || speech.active) nextShot.set(null)
        else {
            nextShot.set(Shot(cut, still))
            if (hwBusy.compareAndSet(false, true)) hwWorker.execute(::readHandwriting)
        }
    }

    private fun readHandwriting() {
        try {
            while (true) {
                val shot = nextShot.getAndSet(null) ?: break
                val t = SystemClock.elapsedRealtime()
                val r = handwriting.read(shot.cut.upright())
                val now = SystemClock.elapsedRealtime()
                val stable = hwStabilizer.add(r.match, now) ?: r.match.takeIf { r.strong }
                runOnUiThread { if (!isDestroyed) onFrame(r.match, stable, r.text, now - t, shot.still, hand) }
                // nog een beeld nodig: meteen het klaarliggende nemen in plaats van op de volgende gedrukte lezing te wachten
                if (stable != null || r.match.status == Status.NONE) break
            }
        } catch (e: Exception) {
            Log.e(TAG, "handschrift", e)
            runOnUiThread { hand.text = "fout: ${e.message}"; stats() }
        } finally {
            hwBusy.set(false)
        }
    }

    internal fun onFrame(raw: Match, m: Match?, lines: String, ms: Long, still: Long, src: Meter = print) {
        src.readMs = ms
        src.text = lines
        val now = SystemClock.elapsedRealtime()
        if (!speech.active) {
            if (raw.status != Status.NONE) lastHit = now
            if (raw.status == Status.SURE) src.sureAt = now
            val other = if (src === print) hand else print
            if (m != null && now - other.sureAt > 1500) render(m, still, now, src)
            else if (raw.status == Status.NONE && now - lastHit > HOLD_MS && shownKey.isNotEmpty()) idle()
        }
        stats()
    }

    private fun render(m: Match, still: Long, now: Long, src: Meter) {
        if (pinned && m.status != Status.SURE) return
        val newLetter = m.status == Status.SURE && still != countedStill
        val key = "${m.status}|${m.key}|${m.entry?.round ?: m.reason}"
        if (key == shownKey && !newLetter) return
        if (newLetter) {
            countedStill = still
            if (key != shownKey) src.times += now - still
        }
        if (key == shownKey) return
        shownKey = key
        pinned = false
        Log.i(TAG, "$key na ${now - still} ms, lezen ${src.readMs} ms (${src.name})")
        display(m, if (src === hand) "handschrift" else "")
    }

    private fun display(m: Match, extra: String = "") {
        val address = m.street!!.display + (m.number?.let { " $it" } ?: "")
        if (m.status == Status.SURE) {
            show(GREEN, address, m.entry!!.short, listOf(m.entry.round, m.entry.note, extra).filter { it.isNotEmpty() }.joinToString(" · "))
            v<View>(R.id.round).performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        } else show(ORANGE, address, sub = listOf(m.reason, extra).filter { it.isNotEmpty() }.joinToString(" · "), choices = m.choices)
    }

    // ---------- spraak ----------
    private fun startSpeech() {
        v<Button>(R.id.mic).text = "Stop"
        show(GREY, "Zeg een straat")
        speech.start()
    }

    internal fun heard(alternatives: List<String>) {
        val best = alternatives.map { it to matcher.analyze(it, voice = true) }
            .maxByOrNull { (_, m) -> m.status.ordinal + m.score / 10 } ?: return
        Log.i(TAG, "gehoord $alternatives -> ${best.second.key}")
        if (best.second.status == Status.NONE) show(GREY, "“${alternatives[0]}”", sub = "Geen straat herkend")
        else display(best.second, "gehoord: “${best.first}”")
    }

    // ---------- scherm ----------
    private fun idle() { shownKey = ""; pinned = false; show(GREY, "Houd een adres in het kader") }

    private fun show(color: Int, street: String, round: String = "", sub: String = "", choices: List<Choice> = emptyList()) {
        v<View>(R.id.result).setBackgroundColor(color)
        v<TextView>(R.id.street).text = street
        v<TextView>(R.id.round).text = round
        v<View>(R.id.round).visibility = if (choices.isEmpty()) View.VISIBLE else View.GONE
        v<TextView>(R.id.sub).text = sub
        val box = v<LinearLayout>(R.id.choices)
        box.removeAllViews()
        for (c in choices) {
            val e = c.entry ?: continue
            box.addView(Button(this).apply {
                text = "${e.short}   ${c.street.display}${if (e.rangeText.isEmpty()) "" else " (${e.rangeText})"}"
                isAllCaps = false
                textSize = 18f
                gravity = Gravity.CENTER
                setOnClickListener {
                    pinned = true
                    lastHit = SystemClock.elapsedRealtime()
                    shownKey = "gekozen"
                    display(Match(Status.SURE, c.street, c.number, e), "gekozen")
                }
            })
        }
    }

    private fun sec(ms: Long) = "%.2f s".format(java.util.Locale.forLanguageTag("nl-BE"), ms / 1000.0)

    private fun stats() {
        fun line(x: Meter) = "${x.name}: lezen ${x.readMs} ms" + if (x.times.isEmpty()) "" else
            " · zeker na ${sec(x.times.last())} · gem. ${sec(x.times.average().toLong())} (${x.times.size})"
        val text = print.text.ifBlank { hand.text }.replace('\n', ' ').take(60)
        v<TextView>(R.id.stats).text = "${line(print)}\n${line(hand)}\n$text"
    }

    companion object {
        private const val TAG = "RondeScanner"
        private const val HOLD_MS = 4000L
        private const val MOTION = 10
        private const val GREEN = 0xFF1F8A3C.toInt()
        private const val ORANGE = 0xFFC46A12.toInt()
        private const val GREY = 0xFF222222.toInt()
    }
}
