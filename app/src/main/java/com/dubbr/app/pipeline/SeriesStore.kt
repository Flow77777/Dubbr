package com.dubbr.app.pipeline

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Permanent, per-series character registry. Each character keeps a stable name,
 * gender, voice (sid in the series voices.bin + the mix recipe that built it),
 * and a speaker embedding so the SAME character is reused across continuation
 * videos. This is what makes voices and names persist between episodes.
 */
data class CharacterProfile(
    var id: String,
    var name: String,
    var gender: String, // "M" or "F"
    var sid: Int, // voice index inside the series voices.bin
    var weights: Map<Int, Float>, // recipe used to create this voice (offline)
    var embedding: FloatArray?, // representative speaker embedding
    var provider: String = "offline", // "offline" | "arena"
    var arenaVoiceId: String? = null, // ID permanente da voz no arena.ai
    var label: String = "", // descrição livre / apelido do personagem
    var createdAt: Long = 0L,
    var locked: Boolean = true, // voz travada: nunca é recriada em continuações
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("gender", gender)
        put("sid", sid)
        val w = JSONObject()
        weights.forEach { (k, v) -> w.put(k.toString(), v) }
        put("weights", w)
        embedding?.let { put("embedding", JSONArray(it.toList())) }
        put("provider", provider)
        put("arenaVoiceId", arenaVoiceId ?: JSONObject.NULL)
        put("label", label)
        put("createdAt", createdAt)
        put("locked", locked)
    }

    companion object {
        fun fromJson(o: JSONObject): CharacterProfile {
            val w = o.optJSONObject("weights")
            val weights = if (w != null) {
                val map = mutableMapOf<Int, Float>()
                w.keys().forEach { map[it.toInt()] = w.getDouble(it).toFloat() }
                map
            } else mutableMapOf()
            val emb = if (o.has("embedding")) {
                val a = o.getJSONArray("embedding")
                FloatArray(a.length()) { a.getDouble(it).toFloat() }
            } else null
            return CharacterProfile(
                id = o.getString("id"),
                name = o.getString("name"),
                gender = o.optString("gender", "F"),
                sid = o.optInt("sid", 0),
                weights = weights,
                embedding = emb,
                provider = o.optString("provider", "offline"),
                arenaVoiceId = o.optString("arenaVoiceId", "").takeIf { it.isNotBlank() },
                label = o.optString("label", ""),
                createdAt = o.optLong("createdAt", 0L),
                locked = o.optBoolean("locked", true),
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CharacterProfile) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()
}

class SeriesStore(private val context: Context) {
    private val root = File(context.filesDir, "series").apply { mkdirs() }

    fun binFor(seriesName: String): File {
        val safe = seriesName.replace("[^a-zA-Z0-9_-]".toRegex(), "_")
        return File(root, "${safe}.bin")
    }

    private fun jsonFor(seriesName: String): File {
        val safe = seriesName.replace("[^a-zA-Z0-9_-]".toRegex(), "_")
        return File(root, "${safe}.json")
    }

    fun listSeries(): List<String> {
        return root.listFiles { f -> f.name.endsWith(".json") }
            ?.map { it.name.removeSuffix(".json").replace("_", " ") }
            ?.sorted() ?: emptyList()
    }

    fun loadCharacters(seriesName: String): MutableList<CharacterProfile> {
        val f = jsonFor(seriesName)
        if (!f.exists()) return mutableListOf()
        val obj = JSONObject(f.readText())
        val arr = obj.optJSONArray("characters") ?: return mutableListOf()
        val out = mutableListOf<CharacterProfile>()
        for (i in 0 until arr.length()) out.add(CharacterProfile.fromJson(arr.getJSONObject(i)))
        return out
    }

    fun saveCharacters(seriesName: String, chars: List<CharacterProfile>) {
        val f = jsonFor(seriesName)
        val obj = JSONObject()
        val arr = JSONArray()
        chars.forEach { arr.put(it.toJson()) }
        obj.put("characters", arr)
        f.writeText(obj.toString(2))
    }

    /** Cosine similarity between two embeddings. */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0f
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        val d = (Math.sqrt(na.toDouble()) * Math.sqrt(nb.toDouble())).toFloat()
        return if (d == 0f) 0f else dot / d
    }
}
