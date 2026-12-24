package com.dubbr.app.pipeline

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineMachineTranslation
import com.k2fsa.sherpa.onnx.OfflineMachineTranslationConfig
import com.k2fsa.sherpa.onnx.OfflineMachineTranslationModelConfig
import com.k2fsa.sherpa.onnx.OfflineMachineTranslationVoxNexusModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig

/**
 * Lazy, cached native engine builders. Building each engine is expensive (hundreds
 * of MB of models), so we build at most once per process and reuse them.
 */
object Engines {
    private var asr: OfflineRecognizer? = null
    private var diar: OfflineSpeakerDiarization? = null
    private var trans: OfflineMachineTranslation? = null
    private var extractor: SpeakerEmbeddingExtractor? = null
    private var tts: OfflineTts? = null
    private var ttsBinPath: String? = null
    private var ttsBinVoices: Int = -1

    @Synchronized
    fun asr(context: Context): OfflineRecognizer {
        if (asr != null) return asr!!
        val dir = ModelManager.pathForKey(context, "whisper")
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = "$dir/base-encoder.onnx",
                    decoder = "$dir/base-decoder.onnx",
                    language = "", // empty -> auto-detect source language
                    task = "transcribe",
                ),
                // The C++ whisper path maps token ids to text via a SymbolTable
                // built from `tokens` — an empty path yields an empty table and
                // silent empty text for every decode.
                tokens = "$dir/base-tokens.txt",
                numThreads = 4,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
        )
        asr = OfflineRecognizer(null, config)
        return asr!!
    }

    @Synchronized
    fun diarizer(context: Context): OfflineSpeakerDiarization {
        if (diar != null) return diar!!
        val pyannote = ModelManager.pathForKey(context, "pyannote")
        val wespeaker = ModelManager.pathForKey(context, "wespeaker")
        val config = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = pyannote),
            ),
            embedding = SpeakerEmbeddingExtractorConfig(
                model = wespeaker,
                numThreads = 4,
                provider = "cpu",
            ),
            clustering = com.k2fsa.sherpa.onnx.FastClusteringConfig(
                numClusters = -1, threshold = 0.5f, computeConfidence = true,
            ),
            minDurationOn = 0.2f,
            minDurationOff = 0.5f,
        )
        diar = OfflineSpeakerDiarization(null, config)
        return diar!!
    }

    @Synchronized
    fun translator(context: Context): OfflineMachineTranslation {
        if (trans != null) return trans!!
        val dir = ModelManager.pathForKey(context, "mt")
        val config = OfflineMachineTranslationConfig(
            model = OfflineMachineTranslationModelConfig(
                voxnexus = OfflineMachineTranslationVoxNexusModelConfig(
                    encoder = "$dir/encoder.onnx",
                    decoder = "$dir/decoder.onnx",
                    tokenizer = "$dir/tokenizer.json",
                ),
                numThreads = 2,
            ),
            // Default; overridden per-stream with the ASR-detected language.
            sourceLanguage = "eng_Latn",
            targetLanguage = "por_Latn",
            maxSourceTokens = 64,
            maxNewTokens = 128,
            splitText = true,
        )
        trans = OfflineMachineTranslation(null, config)
        return trans!!
    }

    @Synchronized
    fun speakerExtractor(context: Context): SpeakerEmbeddingExtractor {
        if (extractor != null) return extractor!!
        val wespeaker = ModelManager.pathForKey(context, "wespeaker")
        extractor = SpeakerEmbeddingExtractor(
            null,
            SpeakerEmbeddingExtractorConfig(
                model = wespeaker, numThreads = 4, provider = "cpu",
            ),
        )
        return extractor!!
    }

    /**
     * Build (or rebuild) the Supertonic TTS engine using a specific voice.bin.
     * Rebuilds when the bin path OR its voice count changes (new voices are
     * appended to the series bin as characters are created), so new sids are
     * always valid.
     */
    @Synchronized
    fun tts(context: Context, voiceBinPath: String): OfflineTts {
        val voices = VoiceCreator.numVoices(java.io.File(voiceBinPath))
        if (tts != null && ttsBinPath == voiceBinPath && ttsBinVoices == voices) return tts!!
        val dir = ModelManager.pathForKey(context, "supertonic")
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = "$dir/duration_predictor.int8.onnx",
                    textEncoder = "$dir/text_encoder.int8.onnx",
                    vectorEstimator = "$dir/vector_estimator.int8.onnx",
                    vocoder = "$dir/vocoder.int8.onnx",
                    ttsJson = "$dir/tts.json",
                    unicodeIndexer = "$dir/unicode_indexer.bin",
                    voiceStyle = voiceBinPath,
                ),
                numThreads = 2,
            ),
        )
        // Drop the old instance first: if construction throws, the engine is
        // left null (rebuilt next call) instead of returning a released object.
        tts?.release()
        tts = null
        val engine = OfflineTts(null, config)
        tts = engine
        ttsBinPath = voiceBinPath
        ttsBinVoices = voices
        return engine
    }

    // Release a single engine the pipeline no longer needs. They are lazy,
    // process-wide singletons built on demand, so dropping one is safe: the
    // next access rebuilds it (cost = a few hundred MB + reload time on the
    // next run). The pipeline releases each engine as soon as its stage is
    // done so peak resident memory stays bounded — this is what makes
    // long (20+ minute) videos work on low-RAM devices.

    @Synchronized
    fun releaseAsr() {
        asr?.release()
        asr = null
    }

    @Synchronized
    fun releaseDiarizer() {
        diar?.release()
        diar = null
    }

    @Synchronized
    fun releaseTranslator() {
        trans?.release()
        trans = null
    }

    @Synchronized
    fun releaseSpeakerExtractor() {
        extractor?.release()
        extractor = null
    }

    @Synchronized
    fun releaseTts() {
        tts?.release()
        tts = null
        ttsBinPath = null
        ttsBinVoices = -1
    }
}
