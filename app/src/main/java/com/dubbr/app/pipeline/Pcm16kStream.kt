package com.dubbr.app.pipeline

/**
 * Incremental, bounded-memory 16 kHz mono converter.
 *
 * Feeds: native-rate interleaved PCM chunks of any size (already decoded).
 * Output: the full 16 kHz mono FloatArray, produced with the exact same
 * linear-interpolation formula and 16-bit rounding as the old one-shot
 * full-buffer resample — bit-for-bit identical output.
 *
 * Why a streaming version: the old code materialized (a) a boxed ArrayList of
 * every native-rate sample, (b) a full native-rate ShortArray, and (c) a full
 * 16 kHz FloatArray — for a ~21-minute stereo video that is 100+ MB of boxed
 * shorts plus ~80–130 MB of byte-aligned buffers, which crashed with
 * "Failed to allocate a 83070912 byte allocation" at "Extraindo áudio...".
 *
 * This implementation keeps only a small bounded rolling window of pending
 * native-rate mono samples (~32 KB) plus the output FloatArray (exactly the
 * same final size as before). Memory stays proportional to the 16 kHz signal,
 * never to the native-rate PCM.
 *
 * Chunks may contain any number of samples — the interleaved→mono fold and the
 * resampler are both incremental, so chunking does not change the output.
 *
 * Hard cap: the output is bounded at [maxSize] (default 32M floats = 128 MB).
 * Input whose 16 kHz output would exceed the cap throws [PreflightException]
 * with a clear, actionable message instead of dying later with a raw
 * OutOfMemoryError.
 */
class Pcm16kStream(
    private val nativeRate: Int,
    private val channels: Int,
    expectedOutputSize: Int = 0,
    maxSize: Int = MAX_PRES_SIZE,
) {
    companion object {
        /** Ceiling for the output buffer — 32M floats = 128 MB. */
        const val MAX_PRES_SIZE = 32 shl 20
    }

    private val hardCap = maxSize
    private val capMessage = "Vídeo muito grande para este dispositivo: o áudio 16 kHz exigido " +
        "(~${hardCap * 4 / (1024 * 1024)} MB de buffer de áudio, sem contar modelos) excede o que o " +
        "dispositivo suporta. Tente um vídeo mais curto ou um dispositivo com mais memória."

    private val ratio = 16000.0 / nativeRate.toDouble()

    // Output buffer: single growing array, final size = floor(totalNative * ratio).
    // [expectedOutputSize] pre-allocates the common case so we never need to grow
    // (and never emit the redundant shrink copy at the end). The pre-size is capped
    // at [MAX_PRES_SIZE]/[maxSize]; growth still handles a huge unknown duration
    // (bounded to the cap — over-cap input throws [PreflightException] instead of
    // OOMing deep in the decode path).
    private var out: FloatArray = try {
        FloatArray(expectedOutputSize.coerceIn(minOf(1 shl 16, hardCap), hardCap))
    } catch (e: OutOfMemoryError) {
        // Honest, actionable abort instead of a raw OOM deep in the decode path.
        throw PreflightException(capMessage, e)
    }
    private var outSize = 0

    // Bounded rolling window of pending native-rate MONO samples.
    private var pending = ShortArray(1 shl 14) // ~32 KB
    private var pendingSize = 0
    private var pendingBase = 0L
    private var totalNative = 0L

    // Interleaved→mono folding state. Only used when channels > 1.
    private val frame = ShortArray(channels)
    private var frameSize = 0
    private val monoScratch = ShortArray(1024)
    private var monoScratchSize = 0

    fun totalSamples(): Long = totalNative

    /**
     * Append [count] decoded native-rate interleaved samples.
     * The chunk need not be aligned to a frame boundary; the fold is incremental,
     * so any [count] works and the output is identical to the one-shot path.
     * The chunk may be reused immediately after this call returns.
     */
    fun append(chunk: ShortArray, count: Int) {
        if (count <= 0) return
        if (channels <= 1) {
            flushScratch()
            appendMono(chunk, count)
            return
        }
        for (i in 0 until count) foldSample(chunk[i])
        flushScratch()
    }

    private fun foldSample(s: Short) {
        frame[frameSize++] = s
        if (frameSize == channels) {
            var sum = 0
            for (c in 0 until channels) sum += frame[c].toInt()
            monoScratch[monoScratchSize++] = (sum / channels).toShort()
            frameSize = 0
            if (monoScratchSize >= monoScratch.size) flushScratch()
        }
    }

    private fun flushScratch() {
        if (monoScratchSize == 0) return
        appendMono(monoScratch, monoScratchSize)
        monoScratchSize = 0
    }

    private fun appendMono(mono: ShortArray, size: Int) {
        var off = 0
        while (off < size) {
            if (pending.size - pendingSize <= 0) flush()
            if (pending.size - pendingSize <= 0) growPending()
            val room = pending.size - pendingSize
            val take = minOf(room, size - off)
            if (take <= 0) { growPending(); continue }
            mono.copyInto(pending, pendingSize, off, off + take)
            pendingSize += take
            off += take
        }
        totalNative += size
        flush()
    }

    private fun growPending() {
        pending = pending.copyOf(pending.size * 2)
    }

    private fun emit(shortOut: Short) {
        if (outSize >= hardCap) throw PreflightException(capMessage)
        if (outSize >= out.size) out = out.copyOf(maxOf(out.size * 2, 1 shl 16))
        out[outSize++] = shortOut / 32768f
    }

    private fun flush() {
        // Emit every output whose second source sample is available right now.
        while (true) {
            val src = outSize / ratio
            val i0 = src.toInt()
            val i1 = i0 + 1
            if (i1 >= pendingBase + pendingSize) break
            val i0L = (i0 - pendingBase).toInt()
            val i1L = (i1 - pendingBase).toInt()
            val frac = src - i0
            val a = pending[i0L].toInt()
            val b = pending[i1L].toInt()
            emit((a + (b - a) * frac).toInt().toShort())
        }
        // Drop the consumed head of the pending window (emitted outputs are
        // guaranteed to be < the next needed index).
        val nextI0 = (outSize / ratio).toInt()
        if (nextI0 > pendingBase) {
            val drop = (nextI0 - pendingBase).toInt()
            val keep = maxOf(0, pendingSize - drop)
            if (keep > 0 && drop < pendingSize) {
                System.arraycopy(pending, drop, pending, 0, keep)
            }
            pendingSize = keep
            // Never point past the end of the stream: a "nextI0" past totalNative
            // must clamp to totalNative or appends would store samples in wrong positions.
            pendingBase = minOf(nextI0.toLong(), totalNative)
        }
    }

    /** Emit the remaining tail (EOF clamp like the old path) and return the signal. */
    fun finish(): FloatArray {
        // Partial trailing frame (if any) is dropped — matches the reference
        // path, which keeps floor(totalInterleaved / channels) mono samples.
        // The leftover frame bytes are intentionally discarded.
        flushScratch()
        val totalFrames = totalNative
        val finalOut = (totalFrames * ratio).toInt()
        if (finalOut > hardCap) throw PreflightException(capMessage)
        while (outSize < finalOut) {
            val src = outSize / ratio
            val i0 = src.toLong().coerceAtMost(totalFrames - 1)
            val i1 = minOf(i0 + 1, totalFrames - 1)
            val i0L = (i0 - pendingBase).toInt().coerceAtLeast(0)
            val i1L = (i1 - pendingBase).toInt().coerceAtLeast(0)
            val frac = src - i0
            val a = pending[i0L].toInt()
            val b = pending[i1L].toInt()
            emit((a + (b - a) * frac).toInt().toShort())
        }
        // Avoid a redundant copy when the pre-sized buffer is already the right size.
        return if (outSize == out.size && outSize == finalOut) out else out.copyOf(finalOut)
    }
}
