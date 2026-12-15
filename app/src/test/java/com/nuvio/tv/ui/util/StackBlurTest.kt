package com.nuvio.tv.ui.util

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StackBlurTest {

    @Test
    fun `uniform image stays uniform and opaque`() {
        val color = 0x00336699
        val pixels = IntArray(40 * 30) { color }

        StackBlur.blur(pixels, 40, 30, radius = 6)

        assertTrue(pixels.all { it == (0xff shl 24) or color })
    }

    @Test
    fun `lookup table is built once per radius`() {
        val first = StackBlur.mulTable(6)

        assertSame(first, StackBlur.mulTable(6))
        val divSumSq = 7 * 7
        assertEquals(256 * divSumSq, first.size)
        assertEquals(255, first.last())
        assertEquals(1, first[divSumSq])
    }

    @Test
    fun `radius shrinks with the downscale factor`() {
        assertEquals(25, BlurTransformation.scaledBlurRadius(25, 1))
        assertEquals(13, BlurTransformation.scaledBlurRadius(25, 2))
        assertEquals(6, BlurTransformation.scaledBlurRadius(25, 4))
        assertEquals(1, BlurTransformation.scaledBlurRadius(2, 4))
        assertEquals(25, BlurTransformation.scaledBlurRadius(25, 0))
    }

    @Test
    fun `downscaled blur looks like the full size blur once scaled back up`() {
        val w = 640
        val h = 360
        val source = photoLikeImage(w, h)

        val full = source.copyOf()
        StackBlur.blur(full, w, h, radius = 25)

        val factor = BlurTransformation.DEFAULT_DOWNSCALE
        val sw = w / factor
        val sh = h / factor
        val small = boxDownscale(source, w, h, factor)
        StackBlur.blur(small, sw, sh, BlurTransformation.scaledBlurRadius(25, factor))
        val upscaled = bilinearUpscale(small, sw, sh, w, h)

        var sum = 0L
        var worst = 0
        for (i in full.indices) {
            for (shift in intArrayOf(16, 8, 0)) {
                val d = abs(((full[i] ushr shift) and 0xff) - ((upscaled[i] ushr shift) and 0xff))
                sum += d
                worst = max(worst, d)
            }
        }
        val mean = sum.toDouble() / (full.size * 3)
        assertTrue("mean channel difference $mean", mean < 2.0)
        assertTrue("worst channel difference $worst", worst < 24)
    }

    /** Smooth gradients plus random blocks of colour, like a frame with flat areas and edges. */
    private fun photoLikeImage(w: Int, h: Int): IntArray {
        val random = Random(42)
        val blocks = Array(h / 24 + 1) { IntArray(w / 24 + 1) { random.nextInt(0, 0x1000000) } }
        return IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val block = blocks[y / 24][x / 24]
            val r = (((block ushr 16) and 0xff) + x * 255 / w) / 2
            val g = (((block ushr 8) and 0xff) + y * 255 / h) / 2
            val b = ((block and 0xff) + (x + y) * 255 / (w + h)) / 2
            (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun boxDownscale(pixels: IntArray, w: Int, h: Int, factor: Int): IntArray {
        val sw = w / factor
        val sh = h / factor
        val area = factor * factor
        return IntArray(sw * sh) { i ->
            val sx = (i % sw) * factor
            val sy = (i / sw) * factor
            var r = 0
            var g = 0
            var b = 0
            for (dy in 0 until factor) for (dx in 0 until factor) {
                val p = pixels[(sy + dy) * w + sx + dx]
                r += (p ushr 16) and 0xff
                g += (p ushr 8) and 0xff
                b += p and 0xff
            }
            (0xff shl 24) or ((r / area) shl 16) or ((g / area) shl 8) or (b / area)
        }
    }

    private fun bilinearUpscale(pixels: IntArray, sw: Int, sh: Int, w: Int, h: Int): IntArray =
        IntArray(w * h) { i ->
            val fx = ((i % w) + 0.5) * sw / w - 0.5
            val fy = ((i / w) + 0.5) * sh / h - 0.5
            val x0 = fx.toInt().coerceIn(0, sw - 1)
            val y0 = fy.toInt().coerceIn(0, sh - 1)
            val x1 = min(x0 + 1, sw - 1)
            val y1 = min(y0 + 1, sh - 1)
            val tx = (fx - x0).coerceIn(0.0, 1.0)
            val ty = (fy - y0).coerceIn(0.0, 1.0)
            var out = 0xff shl 24
            for (shift in intArrayOf(16, 8, 0)) {
                fun c(x: Int, y: Int) = (pixels[y * sw + x] ushr shift) and 0xff
                val top = c(x0, y0) * (1 - tx) + c(x1, y0) * tx
                val bottom = c(x0, y1) * (1 - tx) + c(x1, y1) * tx
                out = out or ((top * (1 - ty) + bottom * ty + 0.5).toInt() shl shift)
            }
            out
        }
}
