package com.blinkchase.arc

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Run on a disposable emulator, never a tester's populated install. */
class DiagnosticStorageTest {
    @Test fun checkpointsExportsAndRetentionUseOnlyDiagnosticStorage() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Diagnostics.initialize(app)
        val unrelated = File(app.filesDir, "diagnostics-test-save.srm").apply { writeText("preserve me") }
        try {
            repeat(15) {
                Diagnostics.begin("TEST", "fixture.so", "Go")
                Diagnostics.gameSelected("PrivateTitle", "/storage/private/PrivateTitle.nds")
                Diagnostics.checkpoint("fixture_checkpoint_ok", "token=sensitive-fixture-token\nGo")
                Diagnostics.checkpoint("startup_failed", "fixture error")
                Diagnostics.finish()
            }
            val sessions = Diagnostics.sessions()
            assertTrue(sessions.size <= 12)
            assertTrue(sessions.all { it.optString("status") == "Completed" || it.optString("console") == "Application" })
            val latest = sessions.first { it.optString("console") == "TEST" }
            assertEquals("fixture_checkpoint_ok", latest.optString("lastSuccessfulCheckpoint"))
            val meta = File(app.noBackupFilesDir, "diagnostics/${latest.getString("id")}/session.json")
            assertTrue(meta.readText().contains("fixture_checkpoint_ok"))
            val rawTrace = File(meta.parentFile, "tombstone.pb").apply { writeText("raw-sensitive-fixture") }
            val archive = Diagnostics.export(false)
            ZipFile(archive).use { zip ->
                assertNotNull(zip.getEntry("report.txt"))
                assertNotNull(zip.getEntry("logs.txt"))
                assertFalse(zip.entries().asSequence().any { it.name.startsWith("raw/") })
                val readable = zip.getInputStream(zip.getEntry("logs.txt")).bufferedReader().readText()
                assertFalse(readable.contains("sensitive-fixture-token"))
                assertFalse(readable.contains("\nGo"))
            }
            val secondArchive = Diagnostics.export(true)
            assertNotEquals(archive.name, secondArchive.name)
            assertTrue(archive.exists())
            ZipFile(secondArchive).use { zip ->
                assertNotNull(zip.getEntry("frames.txt"))
                zip.entries().asSequence().forEach { entry ->
                    assertFalse(entry.name.startsWith("raw/"))
                    val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                    assertFalse(text.contains("raw-sensitive-fixture"))
                    assertFalse(text.contains("PrivateTitle"))
                }
            }
            assertEquals("raw-sensitive-fixture", rawTrace.readText())
            assertFalse(Diagnostics.copyableReport().contains("PrivateTitle"))
            Diagnostics.clear()
            assertEquals("preserve me", unrelated.readText())
        } finally { unrelated.delete() }
    }
}
