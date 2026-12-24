package com.dubbr.app.pipeline

import android.content.Context
import com.dubbr.app.models.ModelManifest
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Downloads the on-device model bundles once (the first time the app runs) and
 * unpacks them locally. Everything after that point runs fully offline.
 *
 * Progress contract: [onProgress] is called with an overall percent in
 * [0, 100] (weighted by bundle count) and a human-readable status. The managed
 * callback is throttled to at most ~4 calls per second so the UI never sees
 * per-chunk updates.
 */
object ModelManager {
    fun modelsRoot(context: Context): File {
        val f = File(context.filesDir, "models")
        f.mkdirs()
        return f
    }

    /** Ensure every bundle is present; reports progress 0..100 (overall). */
    fun ensureModels(
        context: Context,
        onProgress: (percent: Int, message: String) -> Unit,
    ) {
        val root = modelsRoot(context)
        val total = ModelManifest.bundles.size
        var done = 0
        var lastMs = 0L
        fun report(p: Int, msg: String, force: Boolean) {
            val now = System.currentTimeMillis()
            if (force || now - lastMs >= 250) {
                lastMs = now
                onProgress(p, msg)
            }
        }
        for (b in ModelManifest.bundles) {
            val dir = File(root, b.dirName)
            val marker = File(dir, ".ready")
            report((done * 100) / total, "Verificando ${b.key}...", false)
            if (!marker.exists()) {
                report((done * 100) / total, "Baixando ${b.key} (${done + 1}/$total)...", true)
                val zip = File(root, b.zipName)
                val partial = File(root, "${b.zipName}.part")
                try {
                    download(ModelManifest.urlFor(b), partial) { p, bytesRead, totalBytes ->
                        val mb = bytesRead / 1_000_000
                        if (totalBytes > 0) {
                            val totalMb = totalBytes / 1_000_000
                            val overall = ((done * 100 + p) / total)
                            report(
                                overall,
                                "Baixando ${b.key}: $p% ($mb MB / $totalMb MB)",
                                false,
                            )
                        } else {
                            report(
                                (done * 100) / total,
                                "Baixando ${b.key}... $mb MB",
                                false,
                            )
                        }
                    }
                    // Atomic publish: only after the full file has been written.
                    partial.renameTo(zip)
                    unzip(zip, dir)
                    zip.delete()
                    marker.writeText("ok")
                } catch (t: Throwable) {
                    partial.delete()
                    zip.delete()
                    throw RuntimeException("Falha ao baixar/extrair ${b.key}: ${t.message}", t)
                }
                report(((done + 1) * 100) / total, "✔ ${b.key} pronto (${done + 1}/$total)", true)
            }
            done++
        }
        report(100, "Modelos prontos.", true)
    }

    /**
     * Streams [url] to [out]. Manually follows redirects (up to 5 hops) — some
     * WebViews and HttpURLConnection variants are unreliable with the GitHub
     * release-asset redirect chain. Reports bundle percent plus bytes read/total.
     */
    private fun download(
        url: String,
        out: File,
        onProgress: (percent: Int, bytesRead: Long, totalBytes: Long) -> Unit,
    ) {
        var currentUrl = url
        var hops = 0
        while (true) {
            val conn = openConnection(currentUrl)
            val responseCode = conn.responseCode

            if (responseCode in 301..307) {
                val location = conn.getHeaderField("Location")
                    ?: throw RuntimeException("Redirecionamento sem Location (HTTP $responseCode)")
                conn.disconnect()
                if (++hops > 5) throw RuntimeException("Demasiados redirecionamentos")
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }
            if (responseCode !in 200..206) {
                conn.disconnect()
                throw RuntimeException(
                    "HTTP $responseCode ao baixar ${URL(currentUrl).host}"
                )
            }

            val totalBytes: Long = conn.contentLength.takeIf { it > 0 }?.toLong() ?: -1L
            val input = conn.inputStream
            try {
                FileOutputStream(out).use { fos ->
                    val buffer = ByteArray(1 shl 16)
                    var read = 0L
                    var lastReported = -1
                    var lastMbMile = -1
                    var n: Int
                    while (input.read(buffer).also { n = it } > 0) {
                        fos.write(buffer, 0, n)
                        read += n
                        if (totalBytes > 0) {
                            val p = (read * 100 / totalBytes).toInt().coerceIn(0, 100)
                            if (p != lastReported) {
                                lastReported = p
                                onProgress(p, read, totalBytes)
                            }
                        } else {
                            val mb = (read / 10_000_000).toInt()
                            if (mb != lastMbMile) {
                                lastMbMile = mb
                                onProgress(0, read, -1L)
                            }
                        }
                    }
                }
            } finally {
                try { input.close() } catch (_: Exception) {}
                conn.disconnect()
            }
            return
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 60000
        conn.readTimeout = 60000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "Dubbr/1.0 (Android)")
        return conn
    }

    private fun unzip(zip: File, dest: File) {
        dest.mkdirs()
        ZipInputStream(zip.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val file = File(dest, entry.name)
                if (entry.isDirectory) {
                    file.mkdirs()
                } else {
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { os -> zis.copyTo(os) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    /** Recursively find the first file whose name ends with [suffix]. */
    fun findFile(dir: File, suffix: String): String? {
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val f = stack.removeFirst()
            if (f.isDirectory) {
                f.listFiles()?.forEach { stack.add(it) }
            } else if (f.name.endsWith(suffix)) {
                return f.absolutePath
            }
        }
        return null
    }

    fun pathForKey(context: Context, key: String): String {
        val b = ModelManifest.bundles.first { it.key == key }
        val dir = File(modelsRoot(context), b.dirName)
        return when (key) {
            "whisper" -> {
                check(File(dir, "base-decoder.onnx").exists()) { "whisper decoder not found" }
                check(File(dir, "base-encoder.onnx").exists()) { "whisper encoder not found" }
                check(File(dir, "base-tokens.txt").exists()) { "whisper tokenizer (base-tokens.txt) not found" }
                dir.absolutePath
            }
            "pyannote" -> findFile(dir, ".onnx") ?: error("pyannote model not found")
            "wespeaker" -> findFile(dir, ".onnx") ?: error("wespeaker model not found")
            "mt" -> dir.absolutePath
            "supertonic" -> dir.absolutePath
            else -> error("unknown key $key")
        }
    }
}
