package com.dubbr.app.pipeline

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodec.BufferInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min

object AudioUtils {
    private const val TAG = "Dubbr.AudioUtils"
    const val SAMPLE_RATE = 16000

    data class Pcm(val samples: FloatArray, val sampleRate: Int)

    /**
     * Decode the (first) audio track of a video/audio file to 16 kHz mono.
     *
     * Streams the decode chunk by chunk into [Pcm16kStream], so memory stays
     * proportional to the 16 kHz output — never to the native-rate PCM. This
     * avoids the OOM ("Failed to allocate a 83070912 byte allocation") that the
     * old full-buffer path triggered on ~20+ minute videos.
     */
    fun extractMono16k(context: Context, uri: Uri, expectedDurationMs: Long = 0L): Pcm {
        val extractor = MediaExtractor()
        val fd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw RuntimeException("Não foi possível abrir o vídeo (prévia bloqueada).")
        var decoder: MediaCodec? = null
        var outputShorts = ShortArray(8192)
        try {
            extractor.setDataSource(fd.fileDescriptor)
            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    break
                }
            }
            require(audioTrack >= 0) { "Nenhuma trilha de áudio encontrada no vídeo." }
            extractor.selectTrack(audioTrack)
            val inFormat = extractor.getTrackFormat(audioTrack)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            val rate = if (inFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val channels = if (inFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1

            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(inFormat, null, null, 0)
            codec.start()

            // Pre-size the output to the expected final size so the common case
            // never needs to grow (and never does a redundant 16 kHz copy).
            val expectedSamples = (expectedDurationMs * 16000L / 1000L).coerceAtLeast(0).toInt()
            val stream = Pcm16kStream(rate, channels, expectedSamples)
            val info = BufferInfo()
            var inputDone = false
            var outputDone = false
            var sawInputEOS = false

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        buf.clear()
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            sawInputEOS = true
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10000)
                if (outIdx >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                    }
                    if (info.size > 0) {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val n = info.size / 2
                        if (outputShorts.size < n) outputShorts = ShortArray(n)
                        for (i in 0 until n) outputShorts[i] = buf.getShort()
                        stream.append(outputShorts, n)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // ignore
                }
                if (sawInputEOS && outIdx < 0) inputDone = true
            }

            codec.stop()
            codec.release()
            decoder = null
            extractor.release()
            fd.close()

            val pcm = stream.finish()
            Log.i(TAG, "decoded audio: ${pcm.size} 16kHz samples, $rate Hz, $channels ch")
            return Pcm(pcm, SAMPLE_RATE)
        } catch (t: Throwable) {
            try { decoder?.stop() } catch (_: Throwable) {}
            try { decoder?.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
            try { fd.close() } catch (_: Throwable) {}
            if (t is OutOfMemoryError || t.message?.contains("OutOfMemory", ignoreCase = true) == true) {
                // Honest, actionable abort for the extract's failures (pre-size,
                // growth, 16 kHz signal) — not a raw OOM. The failure is that
                // this video cannot be decoded on this device, which is what the
                // user needs to understand.
                throw PreflightException(
                    "Memória insuficiente ao extrair o áudio deste vídeo no dispositivo. " +
                        "Tente um vídeo mais curto ou um dispositivo com mais RAM.", t
                )
            }
            throw t
        }
    }

    /** Duration of the first video/audio track in milliseconds (0 on failure). */
    fun probeVideoDuration(context: Context, uri: Uri): Long {
        return try {
            val extractor = MediaExtractor()
            val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: return 0L
            extractor.setDataSource(fd.fileDescriptor)
            try {
                var durationMicros = 0L
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/") || mime.startsWith("video/")) {
                        if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                            durationMicros = fmt.getLong(MediaFormat.KEY_DURATION)
                        }
                        break
                    }
                }
                maxOf(0L, durationMicros / 1000L)
            } finally {
                extractor.release()
                fd.close()
            }
        } catch (_: Throwable) {
            0L
        }
    }

    /** Runtime/engine slack used in the honest budget (worst case engine set). */
    const val ENGINE_SLACK_BYTES = 180L * 1024 * 1024

    /** Honest memory budget for the pipeline: one 16 kHz signal (in-place mix,
     *  clips dropped per line — no retention) + 25% transient-copy slack
     *  (per-line resample/embed windows) + engines/runtime slack. The v0.2.3
     *  estimate (1.5x signal + 180 MB) was honest for the clips-retaining
     *  pipeline; with the streaming mix the honest peak is ~1.25x signal.
     *  Borderline cases still block on purpose — failing fast with an honest
     *  message beats dying deep with a raw OOM. */
    fun estimateRequiredBytes(durationSec: Double): Long {
        if (durationSec <= 0) return 0L
        val signalBytes = (durationSec * SAMPLE_RATE * 4).toLong()
        return (signalBytes * 5 / 4) + ENGINE_SLACK_BYTES
    }

    /**
     * Pure guard: would the pipeline most likely OOM on this device?
     * Returns false (unknown) if duration or availability cannot be read,
     * and the caller is expected to log and proceed via the bounded-memory
     * extract (which throws [PreflightException] past its hard cap).
     */
    fun isLikelyTooLarge(durationSec: Double, availableBytes: Long): Boolean {
        if (durationSec <= 0 || availableBytes <= 0) return false
        val required = estimateRequiredBytes(durationSec)
        return required > availableBytes * 7 / 10
    }

    /**
     * Apply ONE line's mix in place: duck the original inside [startSec, endSec]
     * (the character's window) and overlay the TTS clip on top, trimmed/padded
     * so the clip never spills past the window. Windows are disjoint by
     * construction (diarization), so this is safe to call per line.
     *
     * Memory: no clip retention — the caller drops the clip immediately after
     * the call, which is the streaming-mix path (peak memory = one signal).
     */
    fun mixLineInto(out: FloatArray, startSec: Double, endSec: Double, clip: FloatArray) {
        mixLineInto(out, startSec, endSec, clip, duckGain = 0.18f, dubGain = 1.0f)
    }

    /** Mix configurável: [duckGain] aplicado ao original e [dubGain] à voz dublada. */
    fun mixLineInto(
        out: FloatArray,
        startSec: Double,
        endSec: Double,
        clip: FloatArray,
        duckGain: Float,
        dubGain: Float = 1.0f,
    ) {
        val total = out.size
        val start = (startSec * SAMPLE_RATE).toInt().coerceAtLeast(0)
        val end = (endSec * SAMPLE_RATE).toInt().coerceAtMost(total)
        if (end <= start) return
        val window = end - start
        for (j in 0 until window) out[start + j] = out[start + j] * duckGain
        val n = min(clip.size, window)
        for (j in 0 until n) out[start + j] += clip[j] * dubGain
    }

    /** In-place soft clip of the whole signal (avoids overflow). */
    fun softClip(out: FloatArray) {
        for (i in out.indices) {
            val v = out[i].coerceIn(-1.2f, 1.2f)
            out[i] = if (v > 1f) 1f else if (v < -1f) -1f else v
        }
    }

    /**
     * Build the final 16 kHz mono mix: place each Portuguese TTS clip inside its
     * original [startSec, endSec] window, duck the original audio underneath it,
     * and pad/trim so a line never spills into the next scene.
     *
     * In-place over [original]; identical semantics to calling [mixLineInto]
     * once per segment followed by [softClip] — kept as one helper because the
     * e2e harness mirrors the same in-place buildMix (see real_pipeline_test.py).
     */
    fun buildMix(
        original: FloatArray,
        segments: List<Pair<Double, Double>>,
        ttsClips: List<FloatArray>,
    ): FloatArray {
        require(segments.size == ttsClips.size)
        for (i in segments.indices) {
            mixLineInto(original, segments[i].first, segments[i].second, ttsClips[i])
        }
        softClip(original)
        return original
    }

    /** Encode the 16 kHz mono mix and mux it with the original video track. */
    fun muxIntoVideo(context: Context, videoUri: Uri, mix: FloatArray, outFile: File) {
        val extractor = MediaExtractor()
        val fd = context.contentResolver.openFileDescriptor(videoUri, "r")!!
        extractor.setDataSource(fd.fileDescriptor)

        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrack = -1
        var muxerVideoTrack = -1
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) {
                videoTrack = i
                break
            }
        }
        require(videoTrack >= 0) { "Nenhuma trilha de vídeo encontrada." }
        extractor.selectTrack(videoTrack)
        val videoFmt = extractor.getTrackFormat(videoTrack)
        muxerVideoTrack = muxer.addTrack(videoFmt)

        val audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val audioFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1
        )
        audioFormat.setInteger(MediaFormat.KEY_BIT_RATE, 96000)
        audioFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
        audioCodec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioCodec.start()
        // The codec's output format carries the AAC AudioSpecificConfig; the
        // muxer must be told this exact format or the file is unreadable.
        val muxerAudioTrack = muxer.addTrack(audioCodec.outputFormat)

        muxer.start()

        // ---- Pass 1: copy the original video track ----------------------
        val vbuf = ByteBuffer.allocate(16 * 1024 * 1024)
        val vinfo = BufferInfo()
        extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        while (true) {
            val idx = extractor.getSampleTrackIndex()
            if (idx != videoTrack) break
            vbuf.clear()
            val size = extractor.readSampleData(vbuf, 0)
            if (size < 0) break
            vinfo.offset = 0
            vinfo.size = size
            vinfo.presentationTimeUs = extractor.sampleTime
            vinfo.flags = extractor.sampleFlags
            muxer.writeSampleData(muxerVideoTrack, vbuf, vinfo)
            extractor.advance()
        }

        // ---- Pass 2: encode the 16 kHz mono mix and write ----------------
        // The mix is encoded straight from the float buffer in blocks — no
        // full-size ShortArray materialized (the audio track can be tens of MB).
        val encoder = audioCodec
        val encInfo = BufferInfo()
        var inputDone = false
        var outputDone = false
        var frameIndex = 0
        var pos = 0
        val block = 2048 // samples per encode input (multiple of 1024)
        while (!outputDone) {
            if (!inputDone) {
                val inIdx = encoder.dequeueInputBuffer(10000)
                if (inIdx >= 0) {
                    val buf = encoder.getInputBuffer(inIdx)!!
                    buf.clear()
                    val remaining = mix.size - pos
                    if (remaining <= 0) {
                        encoder.queueInputBuffer(
                            inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        inputDone = true
                    } else {
                        val take = min(block, remaining)
                        for (j in 0 until take) {
                            val v = (mix[pos + j].coerceIn(-1f, 1f) * 32767f).toInt()
                            buf.putShort(v.toShort())
                        }
                        pos += take
                        val ptsUs = (frameIndex * block * 1_000_000L) / SAMPLE_RATE
                        encoder.queueInputBuffer(inIdx, 0, take * 2, ptsUs, 0)
                        frameIndex++
                    }
                }
            }
            val outIdx = encoder.dequeueOutputBuffer(encInfo, 10000)
            if (outIdx >= 0) {
                val buf = encoder.getOutputBuffer(outIdx)!!
                if (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    if (encInfo.size > 0) {
                        buf.position(encInfo.offset)
                        buf.limit(encInfo.offset + encInfo.size)
                        muxer.writeSampleData(muxerAudioTrack, buf, encInfo)
                    }
                }
                encoder.releaseOutputBuffer(outIdx, false)
                if (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    outputDone = true
                }
            }
        }

        encoder.stop()
        encoder.release()
        muxer.stop()
        muxer.release()
        extractor.release()
        fd.close()
    }

    /** Linear-interpolation resample of a float PCM buffer to an exact length. */
    fun resampleFloats(input: FloatArray, outLen: Int): FloatArray {
        if (outLen <= 0) return FloatArray(0)
        if (input.isEmpty()) return FloatArray(outLen)
        if (outLen == input.size) return input.copyOf()
        val out = FloatArray(outLen)
        val ratio = input.size.toDouble() / outLen
        for (i in 0 until outLen) {
            val src = i * ratio
            val i0 = src.toInt().coerceAtMost(input.size - 1)
            val i1 = (i0 + 1).coerceAtMost(input.size - 1)
            val frac = src - i0
            out[i] = input[i0] + (input[i1] - input[i0]) * frac.toFloat()
        }
        return out
    }
}
