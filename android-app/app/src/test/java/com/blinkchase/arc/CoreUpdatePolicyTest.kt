package com.blinkchase.arc

import org.junit.Assert.assertEquals
import org.junit.Test

class CoreUpdatePolicyTest {
    private val installed = "a".repeat(64)
    @Test fun identicalBuildNeverOffersUpdate() {
        assertEquals(CoreUpdateStatus.CURRENT, CoreUpdatePolicy.compare(installed, installed.uppercase()))
    }
    @Test fun differentVerifiedBuildOffersUpdate() {
        assertEquals(CoreUpdateStatus.AVAILABLE, CoreUpdatePolicy.compare(installed, "b".repeat(64)))
    }
    @Test fun unavailableOrInvalidEvidenceNeverOffersUpdate() {
        listOf(null, "", "1.4.0", "newer", "x".repeat(64)).forEach {
            assertEquals(CoreUpdateStatus.UNKNOWN, CoreUpdatePolicy.compare(installed, it))
        }
        assertEquals(CoreUpdateStatus.UNKNOWN, CoreUpdatePolicy.compare(null, installed))
    }
    @Test fun installedLatestBuildClearsUpdate() {
        val latest = "b".repeat(64)
        assertEquals(CoreUpdateStatus.AVAILABLE, CoreUpdatePolicy.compare(installed, latest))
        assertEquals(CoreUpdateStatus.CURRENT, CoreUpdatePolicy.compare(latest, latest))
    }
}
