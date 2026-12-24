package com.dubbr.app.util

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Simple 16-bit PCM WAV helpers (read/write) plus float<->short conversion. */
object Wav {
    fun floatToShort(samples: FloatArray): ShortArray {
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt()
            out[i] = v.toShort()
        }
        return out
    }

    fun shortToFloat(samples: ShortArray): FloatArray {
        val out = FloatArray(samples.size)
        for (i in samples.indices) out[i] = samples[i] / 32768f
        return out
    }

    /** Write mono 16-bit PCM WAV. */
    fun writeWav(path: String, samples: FloatArray, sampleRate: Int) {
        writeWav(path, floatToShort(samples), sampleRate, 1)
    }

    fun writeWav(path: String, samples: ShortArray, sampleRate: Int, channels: Int = 1) {
        val out = FileOutputStream(path)
        val data = ByteArray(samples.size * 2)
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) bb.putShort(s)
        val header = ByteArrayOutputStream()
        val hb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        hb.put("RIFF".toByteArray(Charsets.US_ASCII))
        hb.putInt(36 + data.size)
        hb.put("WAVE".toByteArray(Charsets.US_ASCII))
        hb.put("fmt ".toByteArray(Charsets.US_ASCII))
        hb.putInt(16)
        hb.putShort(1) // PCM
        hb.putShort(channels.toShort())
        hb.putInt(sampleRate)
        hb.putInt(sampleRate * channels * 2) // byte rate
        hb.putShort((channels * 2).toShort()) // block align
        hb.putShort(16) // bits per sample
        hb.put("data".toByteArray(Charsets.US_ASCII))
        hb.putInt(data.size)
        out.write(hb.array())
        out.write(data)
        out.close()
    }

    /** Read mono 16-bit PCM WAV returning (samples as FloatArray, sampleRate). */
    fun readWav(path: String): Pair<FloatArray, Int> {
        val fis = FileInputStream(path)
        val bytes = fis.readBytes()
        fis.close()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // Minimal parse: find "data" chunk.
        require(bytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray(Charsets.US_ASCII)))
        var pos = 12
        var sampleRate = 44100
        var dataStart = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes.copyOfRange(pos, pos + 4), Charsets.US_ASCII)
            val size = bb.getInt(pos + 4)
            if (id == "fmt ") {
                val sub = ByteBuffer.wrap(bytes.copyOfRange(pos + 8, pos + 8 + 16))
                    .order(ByteOrder.LITTLE_ENDIAN)
                @Suppress("UNUSED_VARIABLE") val audioFormat = sub.getShort()
                @Suppress("UNUSED_VARIABLE") val channels = sub.getShort()
                sampleRate = sub.getInt()
            } else if (id == "data") {
                dataStart = pos + 8
                dataLen = size
                break
            }
            pos += 8 + size + (if (size % 2 == 1) 1 else 0)
        }
        require(dataStart >= 0) { "No data chunk in WAV" }
        val shortCount = dataLen / 2
        val shorts = ShortArray(shortCount)
        val db = ByteBuffer.wrap(bytes.copyOfRange(dataStart, dataStart + dataLen))
            .order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until shortCount) shorts[i] = db.getShort()
        return shortToFloat(shorts) to sampleRate
    }
}
