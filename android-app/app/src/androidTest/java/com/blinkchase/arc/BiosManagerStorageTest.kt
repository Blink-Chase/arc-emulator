package com.blinkchase.arc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Disposable fixtures only; never scans or clears the real user's system directory. */
@RunWith(AndroidJUnit4::class)
class BiosManagerStorageTest {
    @Test fun inodeChangeInvalidatesCacheWhenManagerPreservesSizeAndTimestamp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "bios-identity-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val file = File(root, "system/bios7.bin").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(16384) { 1 }) }
            val timestamp = file.lastModified()
            BiosManager.invalidate()
            assertEquals(BiosManager.BiosStatus.UNVERIFIED, BiosManager.scanBiosFiles(root).first().status)
            val incoming = File(root, "system/incoming.tmp").apply { writeBytes(ByteArray(16384)); setLastModified(timestamp) }
            assertTrue(incoming.renameTo(file))
            assertEquals(BiosManager.BiosStatus.INVALID, BiosManager.scanBiosFiles(root).first().status)
        } finally { root.deleteRecursively() }
    }
    @Test fun androidRenameReplacementKeepsBackupAndRejectsStaleConfirmation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "bios-test-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val req = BiosManager.BIOS_REGISTRY.first { it.fileName == "bios7.bin" }
            val old = ByteArray(16384) { 1 }; val next = ByteArray(16384) { 2 }
            val target = File(root, "system/bios7.bin").apply { parentFile!!.mkdirs(); writeBytes(old) }
            val staged = BiosManager.stage(File(root, "staging"), req, next.inputStream())
            val identity = BiosManager.fingerprint(target)
            BiosManager.publish(root, staged, identity)
            assertArrayEquals(next, target.readBytes())
            val backups = File(root, "bios-backups").listFiles()!!
            assertEquals(1, backups.size); assertArrayEquals(old, backups.single().readBytes())
            val staged2 = BiosManager.stage(File(root, "staging"), req, old.inputStream())
            assertThrows(IllegalStateException::class.java) { BiosManager.publish(root, staged2, identity) }
            assertArrayEquals(next, target.readBytes())
            assertTrue(File(root, "system").listFiles()!!.none { it.name.endsWith(".tmp") })
        } finally { root.deleteRecursively() }
    }
}
