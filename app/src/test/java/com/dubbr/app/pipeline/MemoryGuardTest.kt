package com.dubbr.app.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the preflight OOM guard — the pure math behind the "vídeo muito grande"
 * early-exit. The guard must fire for long videos on low-memory devices and stay
 * silent for normal ones.
 *
 * Honest budget (post streaming-mix): ONE 16 kHz signal (mix is in place, clips
 * are dropped per line) + 25% transient-copy slack + engines/runtime slack —
 * modeled as 1.25x signal + 180 MB. Borderline cases still block on purpose:
 * failing fast with an honest message beats dying deep with a raw OOM.
 */
class MemoryGuardTest {
    @Test
    fun `fails for 21 minute video with only 25 MB free`() {
        // Exactly the failure seen in the user's log: 83 MB signal with 25 MB free
        // (21.6 min video, 16 kHz mono).
        val durationSec = 1295.0
        val availableBytes = 25L * 1024 * 1024
        assertTrue(AudioUtils.isLikelyTooLarge(durationSec, availableBytes))
    }

    @Test
    fun `passes for a short video on a normal device`() {
        // approximately 1 minute video: 1.25x * 3.84 MB + 180 MB ≈ 185 MB — well under 70% of 500 MB.
        assertFalse(AudioUtils.isLikelyTooLarge(60.0, 500L * 1024 * 1024))
    }

    @Test
    fun `passes when available memory is unknown`() {
        assertFalse(AudioUtils.isLikelyTooLarge(1295.0, 0L))
    }

    @Test
    fun `fails for a very long video with limited headroom`() {
        // 20 min, 150 MB avail: 20 min signal = 1200 * 16000 * 4 = 76.8 MB;
        // 1.25x + 180 MB = 96 + 180 = 276 MB > 70% of 150 MB (105 MB) -> blocked
        assertTrue(AudioUtils.isLikelyTooLarge(1200.0, 150L * 1024 * 1024))
    }

    @Test
    fun `estimateRequiredBytes matches the guard math`() {
        // 60 s: signal = 3.84 MB; guard requires 1.25x + 180 MB = 184.8 MB
        val required = AudioUtils.estimateRequiredBytes(60.0)
        assertEquals((60.0 * 16000 * 4).toLong() * 5 / 4 + 180L * 1024 * 1024, required)
        // 21.6 min: signal = ~83 MB; required = ~284 MB
        assertEquals((1295.0 * 16000 * 4).toLong() * 5 / 4 + 180L * 1024 * 1024, AudioUtils.estimateRequiredBytes(1295.0))
    }

    @Test
    fun `estimateRequiredBytes is 0 for unknown duration`() {
        assertEquals(0L, AudioUtils.estimateRequiredBytes(0.0))
        assertEquals(0L, AudioUtils.estimateRequiredBytes(-5.0))
    }

    @Test
    fun `fails for a long video close to the available budget`() {
        // 400 s: signal = 25.6 MB; required = 1.25x * 25.6 + 180 = 212 MB;
        // 70% of 300 MB = 210 MB -> blocked (just over the line)
        assertTrue(AudioUtils.isLikelyTooLarge(400.0, 300L * 1024 * 1024))
    }

    @Test
    fun `passes for a one minute video with moderate headroom`() {
        // 60 s signal = 3.84 MB; 1.25x + 180 MB = 185 MB < 70% of 400 MB (280 MB) -> passes
        assertFalse(AudioUtils.isLikelyTooLarge(60.0, 400L * 1024 * 1024))
    }

}
