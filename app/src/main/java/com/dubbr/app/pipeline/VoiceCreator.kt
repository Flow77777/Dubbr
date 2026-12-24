package com.dubbr.app.pipeline

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Builds new, permanent character voices by mixing the preset Supertonic base
 * voices. A Supertonic voices.bin holds N preset voices as two tensor blocks:
 *   ttl_data: [N, 50, 256] float32   (one "style" embedding per voice)
 *   dp_data : [N,  8, 16 ] float32   (one "duration/pitch" embedding per voice)
 * A new voice = the weighted average of chosen base voices in both blocks,
 * appended to a per-series voices.bin. The returned index is the new voice's sid.
 *
 * Note (limitation): true zero-shot cloning of a real actor's voice is NOT
 * supported by the on-device engines. We approximate "clone" by anchoring the
 * mix to the base voice whose speaker-embedding is closest to the actor's.
 */
object VoiceCreator {
    // Fallbacks if somehow used without a bin; real dims come from the header.
    private const val DEFAULT_TTL_D1 = 50
    private const val DEFAULT_TTL_D2 = 256
    private const val DEFAULT_DP_D1 = 8
    private const val DEFAULT_DP_D2 = 16

    /** Preset voices.bin shipped inside the Supertonic model directory. */
    fun presetBinPath(context: Context): String {
        val dir = ModelManager.pathForKey(context, "supertonic")
        return "$dir/voice.bin"
    }

    /** Number of preset voices (for gender/label mapping). */
    fun numPresetVoices(context: Context): Int {
        val dims = readHeader(File(presetBinPath(context)))
        return dims[0].toInt()
    }

    /** Copy the preset bin into a per-series bin if it does not exist yet. */
    fun ensureSeriesBin(context: Context, seriesBin: File) {
        if (!seriesBin.exists()) {
            File(presetBinPath(context)).copyTo(seriesBin, overwrite = false)
        }
    }

    /** Number of voices currently in a (series) bin. */
    fun numVoices(bin: File): Int = readHeader(bin)[0].toInt()

    /** (n, ttl_d1, ttl_d2, dp_d1, dp_d2) of a bin. */
    fun dims(bin: File): LongArray = readHeader(bin).let { header ->
        LongArray(5) { i ->
            if (i == 0) header[0] else if (i == 1) header[1] else if (i == 2) header[2]
            else if (i == 3) header[4] else header[5]
        }
    }

    /**
     * Append a weighted mix of [weights] (baseVoiceIndex -> weight, indices into
     * the current bin) and return the new voice's sid.
     */
    fun appendMixedVoice(bin: File, weights: Map<Int, Float>): Int {
        require(bin.exists()) { "voices.bin não existe: ${bin.absolutePath}" }
        val header = readHeader(bin)
        val n = header[0].toInt()
        val ttlD1 = header[1].toInt().takeIf { it > 0 } ?: DEFAULT_TTL_D1
        val ttlD2 = header[2].toInt().takeIf { it > 0 } ?: DEFAULT_TTL_D2
        val dpD1 = header[4].toInt().takeIf { it > 0 } ?: DEFAULT_DP_D1
        val dpD2 = header[5].toInt().takeIf { it > 0 } ?: DEFAULT_DP_D2

        val ttlElems = n * ttlD1 * ttlD2
        val dpElems = n * dpD1 * dpD2
        val ttl = readFloats(bin, 48, ttlElems)
        val dp = readFloats(bin, 48 + ttlElems * 4, dpElems)

        require(weights.isNotEmpty()) { "pesos vazios" }
        var wsum = 0f
        weights.forEach { (idx, w) ->
            require(idx in 0 until n) { "índice de voz base inválido: $idx" }
            require(w > 0) { "peso deve ser positivo" }
            wsum += w
        }
        val newTtl = FloatArray(ttlD1 * ttlD2)
        val newDp = FloatArray(dpD1 * dpD2)
        for ((idx, w) in weights) {
            val norm = w / wsum
            val off = idx * ttlD1 * ttlD2
            for (j in newTtl.indices) newTtl[j] += ttl[off + j] * norm
            val offDp = idx * dpD1 * dpD2
            for (j in newDp.indices) newDp[j] += dp[offDp + j] * norm
        }

        val outTtl = ttl + newTtl
        val outDp = dp + newDp
        val newN = n + 1
        writeBin(bin, newN, ttlD1, ttlD2, dpD1, dpD2, outTtl, outDp)
        return n // sid of the newly added voice
    }

    private fun readHeader(bin: File): LongArray {
        FileChannel.open(bin.toPath(), StandardOpenOption.READ).use { ch ->
            val buf = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
            ch.read(buf)
            buf.flip()
            return LongArray(6) { buf.getLong() }
        }
    }

    private fun readFloats(bin: File, offset: Int, count: Int): FloatArray {
        FileChannel.open(bin.toPath(), StandardOpenOption.READ).use { ch ->
            val buf = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN)
            ch.position(offset.toLong())
            var read = 0
            while (read < buf.capacity()) {
                val r = ch.read(buf)
                if (r <= 0) break
                read += r
            }
            buf.flip()
            val out = FloatArray(count)
            buf.asFloatBuffer().get(out)
            return out
        }
    }

    private fun writeBin(
        bin: File,
        n: Int,
        ttlD1: Int,
        ttlD2: Int,
        dpD1: Int,
        dpD2: Int,
        ttl: FloatArray,
        dp: FloatArray,
    ) {
        bin.delete()
        FileChannel.open(
            bin.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING,
        ).use { ch ->
            val header = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
            header.putLong(n.toLong())
            header.putLong(ttlD1.toLong())
            header.putLong(ttlD2.toLong())
            header.putLong(n.toLong())
            header.putLong(dpD1.toLong())
            header.putLong(dpD2.toLong())
            header.flip()
            ch.write(header)
            val ttlBuf = ByteBuffer.allocate(ttl.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            ttlBuf.asFloatBuffer().put(ttl)
            ttlBuf.flip()
            ch.write(ttlBuf)
            val dpBuf = ByteBuffer.allocate(dp.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            dpBuf.asFloatBuffer().put(dp)
            dpBuf.flip()
            ch.write(dpBuf)
        }
    }
}
