package be.robpolus.rondescanner

import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import kotlin.math.abs

/** Knipt het kader uit het helderheidsvlak van het camerabeeld; kleur is niet nodig om te lezen. */
object Frame {
    const val MARGIN_X = 0.03f // rand links/rechts van het kader, als deel van het zichtbare beeld
    const val MARGIN_Y = 0.12f // rand boven/onder

    class Cut(val image: InputImage, val grid: IntArray)

    fun cut(p: ImageProxy): Cut {
        val rot = p.imageInfo.rotationDegrees
        val c = p.cropRect // zichtbare deel, in sensorrichting
        val turned = rot % 180 != 0
        val mx = if (turned) MARGIN_Y else MARGIN_X
        val my = if (turned) MARGIN_X else MARGIN_Y
        val x0 = c.left + (c.width() * mx).toInt()
        val y0 = c.top + (c.height() * my).toInt()
        val w = (c.width() * (1 - 2 * mx)).toInt() and 1.inv()
        val h = (c.height() * (1 - 2 * my)).toInt() and 1.inv()

        val plane = p.planes[0]
        val buf = plane.buffer
        val out = ByteArray(w * h * 3 / 2)
        for (y in 0 until h) {
            buf.position((y0 + y) * plane.rowStride + x0)
            buf.get(out, y * w, w)
        }
        out.fill(128.toByte(), w * h) // NV21 met neutrale kleur

        val grid = IntArray(GRID * GRID)
        for (gy in 0 until GRID) for (gx in 0 until GRID) {
            var sum = 0; var n = 0
            var y = gy * h / GRID
            while (y < (gy + 1) * h / GRID) {
                var x = gx * w / GRID
                while (x < (gx + 1) * w / GRID) { sum += out[y * w + x].toInt() and 255; n++; x += 8 }
                y += 8
            }
            grid[gy * GRID + gx] = sum / maxOf(1, n)
        }
        return Cut(InputImage.fromByteArray(out, w, h, rot, InputImage.IMAGE_FORMAT_NV21), grid)
    }

    /** Gemiddeld verschil in helderheid (0-255) tussen twee beelden: groot = er beweegt een brief. */
    fun difference(a: IntArray, b: IntArray): Int = a.indices.sumOf { abs(a[it] - b[it]) } / a.size

    private const val GRID = 16
}
