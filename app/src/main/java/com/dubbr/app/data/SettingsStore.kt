package com.dubbr.app.data

import android.content.Context

/**
 * Ajustes locais no estilo do AutoDub (autodub.crx), sem nenhuma API,
 * endpoint ou chave: tudo fica no aparelho e o processamento é 100% offline.
 */
data class DubSettings(
    val speechRate: Float = 1.5f,       // AutoDub padrão: 1,5x mantém o ritmo
    val dubVolume: Int = 100,           // 0..100
    val originalAudio: String = "duck", // "duck" | "keep" | "silence"
    val duckLevel: Int = 25,            // 0..90 (% de redução do original)
    val subtitleMode: String = "bilingual", // "bilingual" | "translated" | "hidden"
    val subtitleSize: Int = 100,        // 60..160 (%)
    val transcript: Boolean = true,     // mostrar transcrição traduzida
    val defaultGender: String = "F",    // "F" | "M" (primeiro personagem)
    val sourceLanguage: String = "",    // vazio = detectar automaticamente
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("dubbr_settings_v2", Context.MODE_PRIVATE)

    var speechRate: Float
        get() = prefs.getFloat(KEY_RATE, 1.5f)
        set(value) = prefs.edit().putFloat(KEY_RATE, value.coerceIn(0.8f, 2.0f)).apply()

    var dubVolume: Int
        get() = prefs.getInt(KEY_DUB_VOL, 100)
        set(value) = prefs.edit().putInt(KEY_DUB_VOL, value.coerceIn(0, 100)).apply()

    var originalAudio: String
        get() = prefs.getString(KEY_ORIG_AUDIO, "duck") ?: "duck"
        set(value) = prefs.edit().putString(KEY_ORIG_AUDIO, value).apply()

    var duckLevel: Int
        get() = prefs.getInt(KEY_DUCK, 25)
        set(value) = prefs.edit().putInt(KEY_DUCK, value.coerceIn(0, 90)).apply()

    var subtitleMode: String
        get() = prefs.getString(KEY_SUBTITLES, "bilingual") ?: "bilingual"
        set(value) = prefs.edit().putString(KEY_SUBTITLES, value).apply()

    var subtitleSize: Int
        get() = prefs.getInt(KEY_SUB_SIZE, 100)
        set(value) = prefs.edit().putInt(KEY_SUB_SIZE, value.coerceIn(60, 160)).apply()

    var transcript: Boolean
        get() = prefs.getBoolean(KEY_TRANSCRIPT, true)
        set(value) = prefs.edit().putBoolean(KEY_TRANSCRIPT, value).apply()

    var defaultGender: String
        get() = prefs.getString(KEY_GENDER, "F") ?: "F"
        set(value) = prefs.edit().putString(KEY_GENDER, value).apply()

    var sourceLanguage: String
        get() = prefs.getString(KEY_SOURCE_LANG, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SOURCE_LANG, value.trim().lowercase()).apply()

    fun snapshot(): DubSettings = DubSettings(
        speechRate = speechRate,
        dubVolume = dubVolume,
        originalAudio = originalAudio,
        duckLevel = duckLevel,
        subtitleMode = subtitleMode,
        subtitleSize = subtitleSize,
        transcript = transcript,
        defaultGender = defaultGender,
        sourceLanguage = sourceLanguage,
    )

    companion object {
        private const val KEY_RATE = "speech_rate"
        private const val KEY_DUB_VOL = "dub_volume"
        private const val KEY_ORIG_AUDIO = "original_audio"
        private const val KEY_DUCK = "duck_level"
        private const val KEY_SUBTITLES = "subtitle_mode"
        private const val KEY_SUB_SIZE = "subtitle_size"
        private const val KEY_TRANSCRIPT = "transcript"
        private const val KEY_GENDER = "default_gender"
        private const val KEY_SOURCE_LANG = "source_language"
    }
}
