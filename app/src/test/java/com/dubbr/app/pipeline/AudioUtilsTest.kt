package com.dubbr.app.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests of the pure audio math — no Android framework required. */
class AudioUtilsTest {
    // ---- resampleFloats ---------------------------------------------------

    @Test
    fun `resampleFloats handles empty input`() {
        val out = AudioUtils.resampleFloats(FloatArray(0), 10)
        assertEquals(10, out.size)
        assertTrue(out.all { it == 0f })
    }

    @Test
    fun `resampleFloats with same length is a copy`() {
        val input = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)
        val out = AudioUtils.resampleFloats(input, 4)
        assertArrayEqualsFloat(input, out)
    }

    @Test
    fun `resampleFloats interpolates linearly when stretching`() {
        val input = floatArrayOf(0f, 1f, 0f)
        val out = AudioUtils.resampleFloats(input, 4)
        assertEquals(4, out.size)
        assertEquals(0f, out[0], 0.001f)
        // src for out[1] is 0.75 -> input[0] + (input[1]-input[0]) * 0.75 = 0.75
        assertEquals(0.75f, out[1], 0.001f)
        assertEquals(0f, out[3], 0.001f)
    }

    @Test
    fun `resampleFloats handles out length 0`() {
        val out = AudioUtils.resampleFloats(floatArrayOf(0.5f), 0)
        assertEquals(0, out.size)
    }

    // ---- streaming mix helpers ---------------------------------------------

    @Test
    fun `mixLineInto ducks and overlays only the window`() {
        val original = FloatArray(16000) { 0.5f }
        val clip = FloatArray(8000) { 0.5f }
        AudioUtils.mixLineInto(original, 0.25, 0.75, clip)
        assertEquals(0.5f, original[0], 0.001f)                       // before window: untouched
        assertEquals(0.5f * 0.18f + 0.5f, original[(0.25 * 16000).toInt() + 100], 0.001f) // in window
        assertEquals(0.5f, original[15999], 0.001f)                   // after window: untouched
    }

    @Test
    fun `mixLineInto pads a short clip with ducked silence`() {
        val original = FloatArray(16000) { 0.5f }
        val clip = FloatArray(1000) { 0.5f }
        AudioUtils.mixLineInto(original, 0.25, 0.75, clip)
        val first = (0.25 * 16000).toInt()
        assertEquals(0.5f * 0.18f + 0.5f, original[first + 500], 0.001f)
        assertEquals(0.5f * 0.18f, original[first + 1500], 0.001f)
    }

    @Test
    fun `mixLineInto trims a clip that exceeds the window`() {
        val original = FloatArray(16000) { 0.5f }
        val clip = FloatArray(16000) { 0.5f }
        AudioUtils.mixLineInto(original, 0.25, 0.75, clip)
        val first = (0.25 * 16000).toInt()
        assertEquals(0.5f, original[12000], 0.001f)   // outside window: untouched
        assertEquals(0.5f * 0.18f + 0.5f, original[12000 - 1], 0.001f)
    }

    @Test
    fun `mixLineInto clamps to the signal bounds`() {
        val original = FloatArray(100) { 0.5f }
        val clip = FloatArray(100) { 1.0f }
        AudioUtils.mixLineInto(original, -1.0, 100.0, clip)
        // window spans the whole signal (start clamped at 0) — ducked + clipped
        assertEquals(0.5f * 0.18f + 1.0f, original[0], 0.001f)
        assertEquals(0.5f * 0.18f + 1.0f, original[99], 0.001f)
    }

    @Test
    fun `softClip keeps output in range without clipping outside windows`() {
        val original = FloatArray(100) { 0.5f }
        AudioUtils.softClip(original)
        assertTrue(original.all { it >= -1f && it <= 1f })
        assertEquals(0.5f, original[50], 0.001f)   // untouched region stays
        val hot = FloatArray(4) { 0.95f }
        AudioUtils.mixLineInto(hot, 0.0, 0.001, floatArrayOf(2.0f, 0.0f, 0.0f, 0.0f))
        AudioUtils.softClip(hot)
        assertTrue(hot[0] <= 1f)
        assertEquals(1f, hot[0], 0.001f)
    }

    @Test
    fun `buildMix and the streaming path produce bit-identical output`() {
        val rng = java.util.Random(42)
        val original = FloatArray(48000) { (rng.nextFloat() - 0.5f) * 0.8f }
        val windows = listOf(0.1 to 0.5, 0.5 to 0.9)
        val clips = listOf(FloatArray(4000) { 0.4f }, FloatArray(4000) { 0.4f })
        val a = original.copyOf()
        AudioUtils.mixLineInto(a, windows[0].first, windows[0].second, clips[0])
        AudioUtils.mixLineInto(a, windows[1].first, windows[1].second, clips[1])
        AudioUtils.softClip(a)
        val b = AudioUtils.buildMix(original.copyOf(), windows, clips)
        assertEquals(a.size, b.size)
        for (i in a.indices) assertEquals(a[i], b[i], 0.001f)
    }

    // ---- buildMix ----------------------------------------------------------

    @Test
    fun `buildMix ducks the original only inside the window`() {
        val original = FloatArray(16000) { 0.5f }
        val segments = listOf(0.25 to 0.75)
        val clip = FloatArray(8000) { 0.5f }
        val mix = AudioUtils.buildMix(original, segments, listOf(clip))

        assertEquals(0.5f, mix[0], 0.001f)                       // before window: untouched
        assertEquals(0.5f * 0.18f + 0.5f, mix[(0.25 * 16000).toInt() + 100], 0.001f) // in window
        assertEquals(0.5f, mix[15999], 0.001f)                   // after window: untouched
    }

    @Test
    fun `buildMix pads short clips with ducked silence`() {
        val original = FloatArray(16000) { 0.5f }
        val segments = listOf(0.25 to 0.75)
        val clip = FloatArray(1000) { 0.5f }
        val mix = AudioUtils.buildMix(original, segments, listOf(clip))

        val first = (0.25 * 16000).toInt()
        assertEquals(0.5f * 0.18f + 0.5f, mix[first + 500], 0.001f)   // inside clip
        assertEquals(0.5f * 0.18f, mix[first + 1500], 0.001f)         // after clip: ducked silence
    }

    @Test
    fun `buildMix trims longer clips to the window`() {
        val original = FloatArray(16000) { 0.5f }
        val segments = listOf(0.25 to 0.75)
        val clip = FloatArray(16000) { 0.5f }   // way longer than the 8000-sample window
        val mix = AudioUtils.buildMix(original, segments, listOf(clip))

        val first = (0.25 * 16000).toInt()
        // clip is trimmed to the 8000-sample window: everything after the window must stay untouched
        assertEquals(0.5f, mix[12000], 0.001f)
        assertEquals(0.5f, mix[15999], 0.001f)
        // tail of the window is overlaid
        assertEquals(0.5f * 0.18f + 0.5f, mix[12000 - 1], 0.001f)
    }

    @Test
    fun `buildMix soft clips mix output`() {
        val original = FloatArray(160) { 0.95f }
        val segments = listOf(0.0 to 0.01)   // tiny 160-sample window
        val clip = FloatArray(160) { 2.0f }
        val mix = AudioUtils.buildMix(original, segments, listOf(clip))

        assertTrue(mix.all { it >= -1f && it <= 1f })
    }

    private fun assertArrayEqualsFloat(expected: FloatArray, actual: FloatArray, eps: Float = 0.001f) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i], eps)
    }
}
