package com.dubbr.app.models

/**
 * Describes every on-device model bundle the app needs, and where to fetch it.
 *
 * The bundles are published as plain .zip files (not .tar.bz2) so the app can
 * unpack them with the built-in java.util.zip instead of needing a tar/bzip2
 * implementation. The zips are produced by the `build-models.yml` workflow and
 * published to the `dubbr-models` release of this repository.
 */
data class ModelBundle(
    val key: String,
    val zipName: String,
    val dirName: String,
)

object ModelManifest {
    const val RELEASE_TAG = "dubbr-models"
    private const val BASE =
        "https://github.com/Flow77777/Dubbr/releases/download/$RELEASE_TAG/"

    val bundles = listOf(
        ModelBundle("whisper", "whisper-base.zip", "sherpa-onnx-whisper-base"),
        ModelBundle("pyannote", "pyannote.zip", "sherpa-onnx-pyannote-segmentation-3-0"),
        ModelBundle("wespeaker", "wespeaker.zip", "wespeaker"),
        ModelBundle("mt", "voxnexus-mt-int4.zip", "sherpa-onnx-voxnexus-mt-0.6b-int4"),
        ModelBundle("supertonic", "supertonic3.zip", "sherpa-onnx-supertonic-3-tts-int8-2026-05-11"),
    )

    fun urlFor(b: ModelBundle) = BASE + b.zipName

    /** Absolute path of the unpacked directory for a bundle. */
    fun dirFor(base: String, b: ModelBundle) = "$base/${b.dirName}"
}
