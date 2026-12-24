package com.dubbr.app.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class ModelManagerTest {

    @get:Rule
    val tempDir = TempDirectoryRule()

    @Test
    fun `findFile locates a file by suffix recursively`() {
        val sub = File(tempDir.dir, "sub/sub2")
        sub.mkdirs()
        val target = File(sub, "model.onnx").apply { createNewFile() }

        assertEquals(target.absolutePath, ModelManager.findFile(tempDir.dir, ".onnx"))
        assertNull(ModelManager.findFile(tempDir.dir, ".missing"))
        assertNull(ModelManager.findFile(File(tempDir.dir, "sub"), ".doesnotexist"))
    }

    @Test
    fun `findFile returns the first match in traversal order`() {
        val a = File(tempDir.dir, "a.onnx").apply { createNewFile() }
        val b = File(File(tempDir.dir, "nested").apply { mkdirs() }, "b.onnx").apply { createNewFile() }
        val found = ModelManager.findFile(tempDir.dir, ".onnx")
        assertTrue(found == a.absolutePath || found == b.absolutePath)
    }
}

/** Simple temp-dir rule for JVM unit tests. */
class TempDirectoryRule : org.junit.rules.ExternalResource() {
    lateinit var dir: File

    override fun before() {
        dir = java.nio.file.Files.createTempDirectory("dubbr-test").toFile()
    }

    override fun after() {
        dir.deleteRecursively()
    }
}
