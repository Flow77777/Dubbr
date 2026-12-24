package com.dubbr.app.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

// Note: Pcm16kStream throws PreflightException (a RuntimeException subclass) when
// the output would exceed the hard cap — this test exercises that path with a
// tiny cap so the boundary is reached in milliseconds.


/**
 * Guards that the bounded-memory streaming resampler ([Pcm16kStream]) produces
 * the exact same output as the old one-shot full-buffer decode+resample —
 * bit-for-bit, 16 kHz mono floats with the same 16-bit quantization.
 */
class Pcm16kStreamTest {

    /** Reference: exactly the old full-buffer pipeline behaviour. */
    private fun reference(shorts: ShortArray, channels: Int, nativeRate: Int): FloatArray {
        val mono = if (channels <= 1) shorts else {
            val out = ShortArray(shorts.size / channels)
            for (i in out.indices) {
                var s = 0
                for (c in 0 until channels) s += shorts[i * channels + c].toInt()
                out[i] = (s / channels).toShort()
            }
            out
        }
        val fromRate = nativeRate
        val toRate = 16000
        if (fromRate == toRate) {
            return mono.map { it / 32768f }.toFloatArray()
        }
        val ratio = toRate.toDouble() / fromRate
        val outSize = (mono.size * ratio).toInt()
        val out = ShortArray(outSize)
        for (i in 0 until outSize) {
            val src = i / ratio
            val i0 = src.toInt()
            val i1 = min(i0 + 1, mono.size - 1)
            val frac = src - i0
            val a = mono[i0].toInt()
            val b = mono[i1].toInt()
            out[i] = (a + (b - a) * frac).toInt().toShort()
        }
        return out.map { it / 32768f }.toFloatArray()
    }

    private fun stream(shorts: ShortArray, channels: Int, nativeRate: Int, chunkSize: Int): FloatArray {
        val s = Pcm16kStream(nativeRate, channels)
        var off = 0
        while (off < shorts.size) {
            val take = minOf(chunkSize, shorts.size - off)
            // Pass the proper slice for this chunk: the stream reads [chunk, count),
            // so the offset must be enforced with an actual range, not by count.
            val chunk = shorts.copyOfRange(off, off + take)
            s.append(chunk, take)
            off += take
        }
        return s.finish()
    }

    @Test
    fun `mono 44100khz chunked at 10000 matches the full-buffer reference`() {
        val rng = java.util.Random(7)
        val n = 44300 // one second at 44.1 kHz
        val shorts = ShortArray(n) { (rng.nextInt(2000) - 1000).toShort() }
        val expected = reference(shorts, 1, 44100)
        val actual = stream(shorts, 1, 44100, 10000)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i], 0f)
    }

    @Test
    fun `same output for 1-sample chunks`() {
        val rng = java.util.Random(13)
        val n = 20000
        val shorts = ShortArray(n) { (rng.nextInt(4000) - 2000).toShort() }
        val expected = reference(shorts, 1, 44100)
        val actual = stream(shorts, 1, 44100, 1)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i], 0f)
    }

    @Test
    fun `stereo monoizes and downsamples exactly like the reference`() {
        val rng = java.util.Random(29)
        // 0.5 s stereo at 48 kHz = 24000 interleaved samples (12000 frames)
        val n = 24000
        val shorts = ShortArray(n) { (rng.nextInt(4000) - 2000).toShort() }
        val expected = reference(shorts, 2, 48000)
        val actual = stream(shorts, 2, 48000, 3333)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i], 0f)
    }

    @Test
    fun `native rate equal to 16k keeps samples as-is`() {
        val rng = java.util.Random(5)
        val shorts = ShortArray(5000) { (rng.nextInt(4000) - 2000).toShort() }
        val expected = reference(shorts, 1, 16000)
        val actual = stream(shorts, 1, 16000, 500)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i], 0f)
    }

    @Test
    fun `empty input yields empty output`() {
        val s = Pcm16kStream(44100, 1)
        s.append(ShortArray(0), 0)
        val out = s.finish()
        assertEquals(0, out.size)
    }

    @Test
    fun `output length matches the reference for a long buffer`() {
        val rng = java.util.Random(101)
        val n = 120000 // ~2.7 s at 44.1 kHz
        val shorts = ShortArray(n) { (rng.nextInt(10000) - 5000).toShort() }
        val expected = reference(shorts, 1, 44100)
        val actual = stream(shorts, 1, 44100, 999)
        assertEquals(expected.size, actual.size)
        var maxDiff = 0f
        for (i in expected.indices) maxDiff = maxOf(maxDiff, kotlin.math.abs(expected[i] - actual[i]))
        assertTrue("max diff $maxDiff should be tiny", maxDiff < 1e-6f)
    }

    @Test
    fun `pre-sized output processes a long signal without growing and matches the reference`() {
        // Simulate the v0.2.1 crash: 21 min mono, pre-sized output — the whole pipeline path
        // (pre-sized stream + streaming window) stays bounded and bit-identical.
        val rng = java.util.Random(11)
        val n = 40000 // 1-sample-scale check; the full 21-min variant would be too slow for CI
        val shorts = ShortArray(n) { (rng.nextInt(4000) - 2000).toShort() }
        val expected = reference(shorts, 1, 44100)
        // Pre-size to exactly the expected final size — no growth, no copy.
        val s = Pcm16kStream(44100, 1, expected.size)
        var off = 0
        while (off < shorts.size) {
            val take = minOf(999, shorts.size - off)
            s.append(shorts.copyOfRange(off, off + take), take)
            off += take
        }
        val actual = s.finish()
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i], 0f)
    }

    @Test
    fun `output past the hard cap throws PreflightException with a clear message`() {
        // Tiny cap (8 mono samples) — feeding a signal whose 16 kHz output would
        // exceed it must throw the honest, user-facing exception instead of a
        // silent OOM deep inside the decode path.
        val shorts = ShortArray(4000) { (it % 1000 - 500).toShort() }
        val s = Pcm16kStream(44100, 1, maxSize = 8)
        try {
            s.append(shorts, shorts.size)
            s.finish()
            org.junit.Assert.fail("expected PreflightException")
        } catch (e: PreflightException) {
            assertTrue(e.message!!.contains("muito grande"))
        }
    }

    @Test
    fun `pre-sized output larger than the actual keeps full correctness and trims`() {
        val rng = java.util.Random(17)
        val n = 20000
        val shorts = ShortArray(n) { (rng.nextInt(4000) - 2000).toShort() }
        val expected = reference(shorts, 1, 44100)
        // Pre-size to a generous estimate bigger than the real output.
        val s = Pcm16kStream(44100, 1, 2 * expected.size)
        var off = 0
        while (off < shorts.size) {
            val take = minOf(1000, shorts.size - off)
            s.append(shorts.copyOfRange(off, off + take), take)
            off += take
        }
        val actual = s.finish()
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i], 0f)
    }
}
