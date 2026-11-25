package com.blinkchase.arc

/** A checkpoint or requested test type is never evidence of an Android crash reason. */
object RecoveryPolicy {
    data class Candidate(val id: String, val start: Long, val status: String,
        val testId: String = "", val application: Boolean = true,
        val acknowledged: Boolean = false, val sameProcess: Boolean = false)

    fun pending(candidates: List<Candidate>): String? = candidates
        .filter { !it.sameProcess && shouldOffer(it.status, it.testId, it.application) }
        .maxByOrNull { it.start }?.takeUnless { it.acknowledged }?.id

    fun shouldOffer(status: String, testId: String, application: Boolean): Boolean =
        status.startsWith("Crash (") || status == "ANR" ||
            (status == "Unexpected Exit (unverified)" && (testId.isNotBlank() || !application))

    fun shouldRetry(recovered: Boolean, hasExit: Boolean, sameProcess: Boolean): Boolean =
        recovered && !hasExit && !sameProcess

    fun canRestoreActivity(savedProcess: String?, currentProcess: String): Boolean =
        savedProcess == currentProcess

    fun heading(testId: String, preview: Boolean): String = when {
        preview -> "Recovery Popup Preview"
        testId.isNotBlank() -> "Diagnostic Test Crash"
        else -> "Arc closed unexpectedly"
    }
}
