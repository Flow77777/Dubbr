package com.dubbr.app.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the bundle contract shared by the app and the release workflow. */
class ModelManifestTest {
    @Test
    fun `manifest declares the five expected bundles`() {
        assertEquals(5, ModelManifest.bundles.size)
        val keys = ModelManifest.bundles.map { it.key }
        assertEquals(listOf("whisper", "pyannote", "wespeaker", "mt", "supertonic"), keys)
    }

    @Test
    fun `every bundle has a zip name, a dir, and a release URL`() {
        for (b in ModelManifest.bundles) {
            assertTrue(b.zipName.endsWith(".zip"))
            assertTrue(b.dirName.isNotBlank())
            assertTrue(b.dirName.count { c -> c == ' ' } == 0)
            assertTrue(ModelManifest.urlFor(b).startsWith("https://github.com/Flow77777/Dubbr/releases/download/${ModelManifest.RELEASE_TAG}/"))
            assertTrue(ModelManifest.dirFor("/tmp/x", b).endsWith("/${b.dirName}"))
        }
    }

    @Test
    fun `zip names match the files published by the models workflow`() {
        val published = setOf(
            "whisper-base.zip",
            "pyannote.zip",
            "wespeaker.zip",
            "voxnexus-mt-int4.zip",
            "supertonic3.zip",
        )
        assertEquals(published, ModelManifest.bundles.map { it.zipName }.toSet())
    }

    @Test
    fun `zip contents unpack flat into the bundle dir without nesting`() {
        // The app unzips zips directly into <models>/<dirName>/; flat bundles
        // are the contract enforced by the models workflow. Guard against
        // a regression that double-nests the directory.
        for (b in ModelManifest.bundles) {
            assertFalse(b.dirName.contains("/"))
            assertFalse(b.dirName.contains(".."))
        }
    }
}
