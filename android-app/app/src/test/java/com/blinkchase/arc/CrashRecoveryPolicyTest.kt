package com.blinkchase.arc

import org.junit.Assert.*
import org.junit.Test

class CrashRecoveryPolicyTest {
    private fun event(id: String, time: Long, status: String = "Crash (native)",
        ack: Boolean = false, same: Boolean = false) = RecoveryPolicy.Candidate(
        id, time, status, acknowledged = ack, sameProcess = same)

    @Test fun nativeExitDoesNotRequireTombstoneToOfferRecovery() {
        val status = DiagnosticPolicy.classify(5, false)
        assertEquals("native", RecoveryPolicy.pending(listOf(event("native", 100, status))))
    }

    @Test fun fatalJavaHandlerIsEvidenceWhenAndroidRecordIsMissing() {
        val status = DiagnosticPolicy.classify(null, false, true)
        assertEquals("java", RecoveryPolicy.pending(listOf(event("java", 100, status))))
    }

    @Test fun requestedNativeTestWithoutExitRecordRemainsUnverified() {
        val status = DiagnosticPolicy.classify(null, false)
        assertEquals("Unexpected Exit (unverified)", status)
        val candidate = RecoveryPolicy.Candidate("unknown", 100, status, testId = "unique-test")
        assertEquals("unknown", RecoveryPolicy.pending(listOf(candidate)))
        assertEquals("Diagnostic Test Crash", RecoveryPolicy.heading(candidate.testId, false))
    }

    @Test fun normalAndSystemExitsDoNotTriggerCrashPopups() {
        for (status in listOf("Active", "Completed", "Cancelled", "Failed to start",
            "Deliberate process exit", "System/user termination", "System termination (low memory)")) {
            assertNull(status, RecoveryPolicy.pending(listOf(event("normal", 100, status))))
        }
        assertNull(RecoveryPolicy.pending(listOf(event("idle-death", 100, "Unexpected Exit (unverified)"))))
    }

    @Test fun unexplainedGameDeathIsOfferedWithoutCallingItConfirmedCrash() {
        val candidate = RecoveryPolicy.Candidate("game", 100, DiagnosticPolicy.classify(null, false), application = false)
        assertEquals("game", RecoveryPolicy.pending(listOf(candidate)))
        assertFalse(candidate.status.startsWith("Crash"))
    }

    @Test fun acknowledgementDoesNotResurfaceOldHistoryOrRepeatAfterLateEvidence() {
        val old = event("historical", 100)
        val current = event("acknowledged", 200, ack = true)
        assertNull(RecoveryPolicy.pending(listOf(old, current)))
        assertNull(RecoveryPolicy.pending(listOf(current.copy(status = "Crash (Java/Kotlin)"), old)))
        assertEquals("new-test", RecoveryPolicy.pending(listOf(old, current, event("new-test", 300))))
    }

    @Test fun currentProcessIsNeverMistakenForRecoveredIncident() {
        assertEquals("prior", RecoveryPolicy.pending(listOf(event("prior", 100), event("current", 200, same = true))))
    }

    @Test fun retriesOnlyMissingRecordsFromPriorProcesses() {
        assertTrue(RecoveryPolicy.shouldRetry(true, false, false))
        assertFalse(RecoveryPolicy.shouldRetry(true, true, false))
        assertFalse(RecoveryPolicy.shouldRetry(true, false, true))
        assertFalse(RecoveryPolicy.shouldRetry(false, false, false))
    }

    @Test fun previewNeverClaimsToBeARecordedCrash() {
        assertEquals("Recovery Popup Preview", RecoveryPolicy.heading("even-with-test-id", true))
    }

    @Test fun processDeathCannotRestoreAnActiveGameRoute() {
        assertFalse(RecoveryPolicy.canRestoreActivity("previous-process", "new-process"))
        assertFalse(RecoveryPolicy.canRestoreActivity(null, "new-process"))
        assertTrue(RecoveryPolicy.canRestoreActivity("same-process", "same-process"))
    }
}
