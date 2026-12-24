package com.dubbr.app.pipeline

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.util.Log
import com.dubbr.app.data.DubSettings
import com.dubbr.app.data.ProjectStore
import com.dubbr.app.data.VideoRecord
import com.dubbr.app.pipeline.Engines.asr
import com.dubbr.app.pipeline.Engines.diarizer
import com.dubbr.app.pipeline.Engines.speakerExtractor
import com.dubbr.app.pipeline.Engines.translator
import com.dubbr.app.pipeline.Engines.releaseAsr
import com.dubbr.app.pipeline.Engines.releaseDiarizer
import com.dubbr.app.pipeline.Engines.releaseSpeakerExtractor
import com.dubbr.app.pipeline.Engines.releaseTts
import com.dubbr.app.pipeline.Engines.releaseTranslator
import com.dubbr.app.pipeline.Engines.tts
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationSegment
import java.io.File
import java.util.Locale

/**
 * Dubbr v2.0.0 — 100% offline, sem API e sem chave.
 * Entrada: somente arquivo de vídeo escolhido pelo usuário.
 * Inspirado no AutoDub (autodub.crx): velocidade 1,5x, áudio original abaixado,
 * legendas bilíngues/só tradução + transcrição, vozes feminina/masculina.
 */
object DubbingPipeline {
    private const val TAG = "Dubbr.Pipeline"
    private const val MATCH_THRESHOLD = 0.55f

    data class SegmentLine(
        val start: Double,
        val end: Double,
        val speaker: Int,
        var originalText: String,
        var text: String,            // traduzido PT-BR
        var embedding: FloatArray?,
        var characterId: String?,
        var characterName: String = "",
    )

    data class DubbedLine(
        val start: Double,
        val end: Double,
        val speaker: String,
        val original: String,
        val translated: String,
    )

    data class DubbingOptions(
        val continuation: Boolean = false,
        val title: String = "",
        val settings: DubSettings = DubSettings(),
    )

    data class DubbingResult(
        val outputFile: File,
        val srtFile: File,
        val transcript: List<DubbedLine>,
        val detectedLang: String,
    )

    fun run(
        context: Context,
        videoUri: Uri,
        seriesName: String,
        onProgress: (percent: Int, message: String) -> Unit,
        options: DubbingOptions = DubbingOptions(),
    ): DubbingResult {
        val cfg = options.settings
        Log.i(TAG, "dubbing local $videoUri para '$seriesName' continuation=${options.continuation}")

        // Preflight honesto de memória.
        val durationMs = AudioUtils.probeVideoDuration(context, videoUri)
        val durationSec = durationMs / 1000.0
        if (durationMs <= 0) {
            Log.w(TAG, "duração desconhecida; extração limitada por teto rígido")
        } else {
            val available = availMemBytes(context)
            if (available > 0 && AudioUtils.isLikelyTooLarge(durationSec, available)) {
                val estMb = AudioUtils.estimateRequiredBytes(durationSec) / (1024 * 1024)
                throw PreflightException(
                    "Vídeo muito grande para este dispositivo: exige ~$estMb MB de RAM " +
                        "(áudio + mix + modelos); este aparelho tem ~${available / (1024 * 1024)} MB livres. " +
                        "Tente um vídeo mais curto ou um dispositivo com mais memória."
                )
            }
        }

        onProgress(2, "Extraindo áudio...")
        val pcm = AudioUtils.extractMono16k(context, videoUri, durationMs)
        val samples = pcm.samples
        val sr = pcm.sampleRate
        if (samples.isEmpty()) error("Áudio vazio ou indecodificável.")

        // Idioma de origem
        onProgress(6, "Detectando idioma...")
        val asrEngine = asr(context)
        val detectedLang = if (cfg.sourceLanguage.isNotBlank()) {
            cfg.sourceLanguage
        } else {
            val probe = samples.copyOfRange(0, minOf(samples.size, sr * 20))
            run {
                val st = asrEngine.createStream()
                try {
                    st.acceptWaveform(probe, sr)
                    asrEngine.decode(st)
                    asrEngine.getResult(st).lang.ifBlank { "en" }
                } finally {
                    st.release()
                }
            }
        }
        Log.i(TAG, "idioma detectado: $detectedLang")

        // Diarização
        onProgress(12, "Diarização de locutores...")
        val segs: Array<OfflineSpeakerDiarizationSegment> = diarizer(context).process(samples)
        releaseDiarizer()

        // ASR por segmento
        onProgress(30, "Reconhecendo fala (ASR)...")
        val lines = mutableListOf<SegmentLine>()
        for ((idx, s) in segs.withIndex()) {
            onProgress(30 + ((idx * 20) / maxOf(1, segs.size)), "Reconhecendo (${idx + 1}/${segs.size})")
            val i0 = (s.start * sr).toInt().coerceAtLeast(0)
            val i1 = (s.end * sr).toInt().coerceAtMost(samples.size)
            if (i1 - i0 < sr / 2) continue
            val st = asrEngine.createStream()
            val text: String
            try {
                st.acceptWaveform(samples.copyOfRange(i0, i1), sr)
                asrEngine.decode(st)
                text = asrEngine.getResult(st).text
            } finally {
                st.release()
            }
            val cleaned = text.trim().replace(Regex("\\s+"), " ")
            if (cleaned.isEmpty()) continue
            lines.add(
                SegmentLine(
                    start = s.start.toDouble(), end = s.end.toDouble(), speaker = s.speaker,
                    originalText = cleaned, text = cleaned, embedding = null, characterId = null,
                )
            )
        }
        releaseAsr()
        if (lines.isEmpty()) error("Nenhuma fala detectada no vídeo. O áudio pode estar mudo ou muito baixo.")

        // Personagens e vozes permanentes (OFFLINE)
        onProgress(50, "Identificando personagens (vozes permanentes)...")
        val projectStore = ProjectStore(context)
        val project = projectStore.load(seriesName) ?: projectStore.create(seriesName)
        val characters = project.characters
        val bin = SeriesStore(context).binFor(seriesName)
        val extractor = speakerExtractor(context)

        val speakerMap = mutableMapOf<String, String>()
        if (options.continuation) {
            project.videos.lastOrNull()?.speakerMap?.let { speakerMap.putAll(it) }
            Log.i(TAG, "continuação: ${characters.size} personagens herdados")
        }
        val byId = characters.associateBy { it.id }.toMutableMap()

        fun embeddingFor(start: Double, end: Double): FloatArray? {
            val i0 = (start * sr).toInt().coerceAtLeast(0)
            val i1 = (end * sr).toInt().coerceAtMost(samples.size)
            if (i1 <= i0 + 100) return null
            val st = extractor.createStream()
            st.acceptWaveform(samples.copyOfRange(i0, i1), sr)
            st.inputFinished()
            val emb = extractor.compute(st)
            st.release()
            return emb
        }

        var nextCharIndex = characters.size
        for (line in lines) {
            val emb = embeddingFor(line.start, line.end)
            line.embedding = emb
            var matched: CharacterProfile? = null
            if (emb != null) {
                var best = -1f
                for (c in characters) {
                    if (c.embedding == null) continue
                    val sim = projectStore.cosineCompat(emb, c.embedding!!)
                    if (sim > best) { best = sim; matched = c }
                }
                if (best < MATCH_THRESHOLD) matched = null
            }
            if (matched == null && options.continuation) {
                matched = speakerMap[line.speaker.toString()]?.let { byId[it] }
            }
            if (matched == null) {
                val gender = if (nextCharIndex == 0) cfg.defaultGender
                             else if (nextCharIndex % 2 == 0) "F" else "M"
                val id = "c${nextCharIndex + 1}"
                val name = if (gender == "F") "Personagem ${nextCharIndex + 1} (F)"
                           else "Personagem ${nextCharIndex + 1} (M)"
                VoiceCreator.ensureSeriesBin(context, bin)
                val weights = defaultRecipe(gender, nextCharIndex, VoiceCreator.numVoices(bin))
                val sid = VoiceCreator.appendMixedVoice(bin, weights)
                matched = CharacterProfile(
                    id = id, name = name, gender = gender, sid = sid,
                    weights = weights, embedding = emb, provider = "offline",
                    createdAt = System.currentTimeMillis(), locked = true,
                )
                characters.add(matched)
                byId[matched.id] = matched
                nextCharIndex++
                projectStore.save(project)
                Log.i(TAG, "nova voz offline ${matched.name} sid=$sid")
            } else {
                if (matched.embedding == null && emb != null) matched.embedding = emb
                Log.i(TAG, "reutilizando voz permanente ${matched.id} sid=${matched.sid}")
            }
            line.characterId = matched.id
            line.characterName = matched.name
            speakerMap[line.speaker.toString()] = matched.id
        }
        releaseSpeakerExtractor()
        projectStore.save(project)

        // Tradução PT-BR
        onProgress(60, "Traduzindo para português...")
        val mt = translator(context)
        fun translateLine(text: String, sourceLang: String): String? {
            val stream = mt.createStream()
            return try {
                stream.setSourceText(text)
                stream.setOption("source_language", sourceLang)
                mt.translateStream(stream)
                stream.getResult().text.takeIf { it.isNotBlank() }
            } catch (t: Throwable) {
                Log.w(TAG, "MT falhou ($sourceLang): ${t.message}")
                null
            } finally {
                stream.release()
            }
        }
        for ((i, line) in lines.withIndex()) {
            val pt = translateLine(line.text, detectedLang)
                ?: if (detectedLang.lowercase() != "en") translateLine(line.text, "en") else null
            line.text = pt ?: line.text
            onProgress(60 + (i * 15) / maxOf(1, lines.size), "Traduzindo (${i + 1}/${lines.size})")
        }
        releaseTranslator()

        // Síntese + mix com ajustes AutoDub
        onProgress(80, "Sintetizando vozes (TTS local)...")
        val ttsEngine = tts(context, bin.absolutePath)
        val duckGain = when (cfg.originalAudio) {
            "silence" -> 0.0f
            "keep" -> 1.0f
            else -> (1.0f - cfg.duckLevel / 100.0f).coerceIn(0.05f, 1.0f)
        }
        val dubGain = cfg.dubVolume / 100.0f
        val charById = characters.associateBy { it.id }
        for ((i, line) in lines.withIndex()) {
            val c = charById[line.characterId] ?: continue
            val audio = ttsEngine.generateWithConfig(
                text = line.text,
                config = GenerationConfig(
                    sid = c.sid,
                    speed = cfg.speechRate,
                    extra = mapOf("lang" to "pt"),
                ),
            ).samples
            val target16k = ((line.end - line.start) * AudioUtils.SAMPLE_RATE).toInt()
            val clip = if (target16k <= 0) audio else AudioUtils.resampleFloats(audio, target16k)
            AudioUtils.mixLineInto(samples, line.start, line.end, clip, duckGain, dubGain)
            onProgress(80 + (i * 15) / maxOf(1, lines.size), "Sintetizando (${i + 1}/${lines.size})")
        }
        releaseTts()

        // Exportar MP4 + SRT
        onProgress(95, "Mixando e exportando vídeo...")
        AudioUtils.softClip(samples)
        val outDir = File(context.filesDir, "outputs").apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        val outFile = File(outDir, "dubbed_$stamp.mp4")
        AudioUtils.muxIntoVideo(context, videoUri, samples, outFile)

        val transcript = lines.map {
            DubbedLine(it.start, it.end, it.characterName, it.originalText, it.text)
        }
        val srtFile = File(outDir, "dubbed_$stamp.srt")
        srtFile.writeText(buildSrt(transcript, cfg.subtitleMode), Charsets.UTF_8)

        project.videos.add(
            VideoRecord(
                id = "v$stamp",
                title = options.title.ifBlank { outFile.name },
                outputFile = outFile.absolutePath,
                srtFile = srtFile.absolutePath,
                createdAt = stamp,
                sourceLanguage = detectedLang,
                durationSec = durationSec,
                lines = lines.size,
                characters = characters.size,
                speakerMap = speakerMap.toMap(),
            )
        )
        projectStore.save(project)

        onProgress(100, "Pronto: ${outFile.name}")
        return DubbingResult(outFile, srtFile, transcript, detectedLang)
    }

    /** Gera SRT no modo escolhido (bilíngue, só tradução ou oculto). */
    fun buildSrt(lines: List<DubbedLine>, mode: String): String {
        if (mode == "hidden") return ""
        return buildString {
            for ((idx, l) in lines.withIndex()) {
                appendLine(idx + 1)
                appendLine("${fmt(l.start)} --> ${fmt(l.end)}")
                if (mode == "bilingual") {
                    appendLine(l.original)
                    appendLine(l.translated)
                } else {
                    appendLine(l.translated)
                }
                appendLine()
            }
        }
    }

    private fun fmt(seconds: Double): String {
        val ms = (seconds * 1000).toLong().coerceAtLeast(0)
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1000
        val r = ms % 1000
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, r)
    }

    private fun availMemBytes(context: Context): Long {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.availMem
        } catch (_: Throwable) {
            0L
        }
    }

    private fun defaultRecipe(gender: String, index: Int, nVoices: Int): Map<Int, Float> {
        require(nVoices >= 2) { "bin tem poucas vozes base: $nVoices" }
        val femalePool = (0 until nVoices / 2).toList()
        val malePool = (nVoices / 2 until nVoices).toList()
        val pool = if (gender == "F") femalePool.ifEmpty { (0 until nVoices).toList() }
                   else malePool.ifEmpty { (0 until nVoices).toList() }
        val a = pool[index % pool.size]
        val b = pool[(index + 1) % pool.size]
        return mapOf(a to 0.6f, b to 0.4f)
    }
}
