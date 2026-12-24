package com.dubbr.app.data

import android.content.Context
import com.dubbr.app.pipeline.CharacterProfile
import com.dubbr.app.pipeline.SeriesStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Um registro de vídeo dublado dentro de um projeto.
 * [speakerMap]Fixa o locutor da diarização (ex.: "0") ao personagem permanente
 * (ex.: "c1"), garantindo continuidade mesmo quando o embedding é incerto.
 */
data class VideoRecord(
    var id: String,
    var title: String,
    var sourceType: String = "file",
    var outputFile: String = "",
    var srtFile: String = "",
    var createdAt: Long = 0L,
    var sourceLanguage: String = "",
    var durationSec: Double = 0.0,
    var lines: Int = 0,
    var characters: Int = 0,
    var speakerMap: Map<String, String> = emptyMap(),
    var voiceProvider: String = "offline",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("sourceType", "file")
        put("outputFile", outputFile)
        put("srtFile", srtFile)
        put("createdAt", createdAt)
        put("sourceLanguage", sourceLanguage)
        put("durationSec", durationSec)
        put("lines", lines)
        put("characters", characters)
        put("voiceProvider", voiceProvider)
        put("speakerMap", JSONObject().apply { speakerMap.forEach { (k, v) -> put(k, v) } })
    }

    companion object {
        fun fromJson(o: JSONObject): VideoRecord {
            val sm = o.optJSONObject("speakerMap")
            val map = mutableMapOf<String, String>()
            if (sm != null) sm.keys().forEach { map[it] = sm.getString(it) }
            return VideoRecord(
                id = o.optString("id", "v1"),
                title = o.optString("title", "Vídeo"),
                sourceType = "file",
                outputFile = o.optString("outputFile", ""),
                srtFile = o.optString("srtFile", ""),
                createdAt = o.optLong("createdAt", 0L),
                sourceLanguage = o.optString("sourceLanguage", ""),
                durationSec = o.optDouble("durationSec", 0.0),
                lines = o.optInt("lines", 0),
                characters = o.optInt("characters", 0),
                speakerMap = map,
                voiceProvider = o.optString("voiceProvider", "offline"),
            )
        }
    }
}

/** Projeto = conjunto de vídeos + biblioteca permanente de vozes dos personagens. */
data class Project(
    var name: String,
    var createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis(),
    var sourceLanguage: String = "",
    var voiceProvider: String = "auto",
    val videos: MutableList<VideoRecord> = mutableListOf(),
    val characters: MutableList<CharacterProfile> = mutableListOf(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", 2)
        put("name", name)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        put("sourceLanguage", sourceLanguage)
        put("voiceProvider", voiceProvider)
        val vids = JSONArray()
        videos.forEach { vids.put(it.toJson()) }
        put("videos", vids)
        // Mantém a chave "characters" para compatibilidade com SeriesStore.
        val chars = JSONArray()
        characters.forEach { chars.put(it.toJson()) }
        put("characters", chars)
    }

    companion object {
        fun fromJson(o: JSONObject): Project {
            val p = Project(
                name = o.optString("name", "Projeto"),
                createdAt = o.optLong("createdAt", 0L),
                updatedAt = o.optLong("updatedAt", 0L),
                sourceLanguage = o.optString("sourceLanguage", ""),
                voiceProvider = o.optString("voiceProvider", "auto"),
            )
            val vids = o.optJSONArray("videos")
            if (vids != null) for (i in 0 until vids.length()) {
                p.videos.add(VideoRecord.fromJson(vids.getJSONObject(i)))
            }
            val chars = o.optJSONArray("characters")
            if (chars != null) for (i in 0 until chars.length()) {
                p.characters.add(CharacterProfile.fromJson(chars.getJSONObject(i)))
            }
            return p
        }
    }
}

/**
 * Armazena todos os projetos do usuário em arquivos JSON locais, no mesmo
 * diretório usado por [SeriesStore] (compatibilidade com versões 0.1.x/0.2.x).
 * O backup/exportação produz o mesmo formato publicado em `data/schema/`.
 */
class ProjectStore(private val context: Context) {
    private val seriesStore = SeriesStore(context)
    private val root = File(context.filesDir, "series").apply { mkdirs() }

    fun fileFor(name: String): File = seriesStore.binFor(name)
        .name.removeSuffix(".bin").let { File(root, "$it.json") }

    fun cosineCompat(a: FloatArray, b: FloatArray): Float = seriesStore.cosine(a, b)

    fun listProjects(): List<Project> {
        return root.listFiles { f -> f.name.endsWith(".json") }
            ?.mapNotNull { f ->
                runCatching { Project.fromJson(JSONObject(f.readText())) }.getOrNull()
            }
            ?.sortedByDescending { it.updatedAt }
            ?: emptyList()
    }

    fun load(name: String): Project? {
        val f = fileFor(name)
        if (!f.exists()) return null
        return runCatching { Project.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    fun save(project: Project) {
        project.updatedAt = System.currentTimeMillis()
        fileFor(project.name).writeText(project.toJson().toString(2))
    }

    fun create(name: String): Project {
        val clean = sanitize(name)
        val existing = load(clean)
        if (existing != null) return existing
        val p = Project(name = clean)
        save(p)
        return p
    }

    fun delete(name: String) {
        fileFor(name).delete()
        seriesStore.binFor(name).delete()
    }

    fun rename(oldName: String, newName: String): Project? {
        val src = load(oldName) ?: return null
        val clean = sanitize(newName)
        if (clean == oldName) return src
        if (load(clean) != null) return null
        val oldFile = fileFor(oldName)
        val oldBin = seriesStore.binFor(oldName)
        src.name = clean
        save(src)
        oldFile.delete()
        if (oldBin.exists()) oldBin.copyTo(seriesStore.binFor(clean), overwrite = true)
        oldBin.delete()
        return src
    }

    fun exportAll(): String {
        val arr = JSONArray()
        listProjects().forEach { arr.put(it.toJson()) }
        return JSONObject().apply {
            put("format", "dubbr-projects")
            put("version", 1)
            put("exportedAt", System.currentTimeMillis())
            put("projects", arr)
        }.toString(2)
    }

    fun importAll(json: String): Int {
        val obj = JSONObject(json)
        val arr = obj.optJSONArray("projects") ?: return 0
        var count = 0
        for (i in 0 until arr.length()) {
            val p = Project.fromJson(arr.getJSONObject(i))
            if (p.name.isBlank()) continue
            save(p)
            count++
        }
        return count
    }

    companion object {
        fun sanitize(name: String): String =
            name.trim().replace(Regex("[\\\\/:*?\"<>|\\n\\r]+"), " ").take(80).ifBlank { "Projeto" }
    }
}
