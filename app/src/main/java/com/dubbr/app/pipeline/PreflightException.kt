package com.dubbr.app.pipeline

/**
 * Expected, user-facing abort: the video cannot fit onto this device (preflight
 * guard, the hard-capped extract, or a pre-allocation that cannot be honored).
 * Distinct from an unexpected failure so the UI can show the message verbatim
 * instead of a generic "Falha: ...". The optional [cause] (e.g. the underlying
 * OutOfMemoryError) is kept for the log, not shown to the user.
 */
class PreflightException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
