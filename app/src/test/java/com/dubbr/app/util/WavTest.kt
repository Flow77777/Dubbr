package com.dubbr.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class WavTest {
    @Test
    fun `float to short and back rounds within tolerance`() {
        val input = floatArrayOf(0.5f, -0.5f, 1.0f, -1.0f, 0f)
        val shorts = Wav.floatToShort(input)
        val back = Wav.shortToFloat(shorts)

        assertEquals(0.5f, back[0], 0.02f)
        assertEquals(-0.5f, back[1], 0.02f)
        assertEquals(0.99997f, back[2], 0.001f)
        assertEquals(-0.99997f, back[3], 0.001f)
        assertEquals(0f, back[4], 0.001f)
    }

    @Test
    fun `float to short clamps to 16 bits`() {
        val shorts = Wav.floatToShort(floatArrayOf(5f, -5f))
        // Symmetric clamp: +/-1.0f becomes +/-32767 (full scale of 32767-scaled float).
        assertEquals(32767, shorts[0].toInt())
        assertEquals(-32767, shorts[1].toInt())
    }
}
