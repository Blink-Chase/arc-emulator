package com.blinkchase.arc

import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Storage/export fixtures are Completed sessions, never simulated crash history. */
class RecoveryAcknowledgementStorageTest {
    @Test fun acknowledgementIsDurableAndReportsRemainSanitizedWithoutDeletingIncident() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "storage-fixture-${UUID.randomUUID()}"
        val dir = File(app.noBackupFilesDir, "diagnostics/$id").apply { mkdirs() }
        val meta = File(dir, "session.json")
        val label = "PrivateFixtureGame${UUID.randomUUID()}"
        try {
            meta.writeText(JSONObject().put("schema", 1).put("id", id).put("status", "Completed")
                .put("console", "TEST").put("core", "fixture").put("start", 1L)
                .put("privatePath", "/storage/emulated/0/PrivateFixture/file.nds")
                .put("token", "private-fixture-token").put("fixtureLabel", label).toString())
            File(dir, "local-game-label.txt").writeText(label)
            File(dir, "tombstone.pb").writeText("raw-sensitive-fixture-never-export-by-default")
            Diagnostics.acknowledgeRecovery(id)
            val acknowledged = JSONObject(AtomicFile(meta).openRead().bufferedReader().use { it.readText() })
            assertTrue(acknowledged.getBoolean("recoveryAcknowledged"))
            assertTrue(acknowledged.getLong("recoveryAcknowledgedAt") > 0)
            assertEquals("Completed", acknowledged.getString("status"))
            assertTrue(File(dir, "tombstone.pb").isFile)
            assertNotNull(Diagnostics.sessions().firstOrNull { it.optString("id") == id })
            val copy = Diagnostics.copyableReport()
            assertFalse(copy.contains(label))
            assertFalse(copy.contains("PrivateFixture/file.nds"))
            assertFalse(copy.contains("private-fixture-token"))
            assertFalse(copy.contains("raw-sensitive-fixture-never-export-by-default"))
        } finally { dir.deleteRecursively() }
    }
}
