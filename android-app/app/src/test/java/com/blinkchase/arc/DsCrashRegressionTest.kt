package com.blinkchase.arc

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class DsCrashRegressionTest {
    private fun root() = Files.createTempDirectory("arc-recovery-test").toFile()
    @Test fun missingFilesNeverRequireRecovery() {
        val root=root();try { assertTrue(DsPlaceholderRecovery.find(root).isEmpty()) } finally { root.deleteRecursively() }
    }
    @Test fun nonzeroUnknownDumpsAreNotOfferedForAutomaticRemoval() {
        val root=root();try {
            File(root,"system/bios7.bin").apply { parentFile!!.mkdirs();writeBytes(ByteArray(16384){1}) }
            assertTrue(DsPlaceholderRecovery.find(root).isEmpty())
        } finally { root.deleteRecursively() }
    }
    @Test fun confirmedZeroRecoveryPreservesBackupsSavesAndOtherBios() {
        val root=root();try {
            val bios=File(root,"system/bios7.bin").apply{parentFile!!.mkdirs();writeBytes(ByteArray(16384))}
            val other=File(root,"system/gba_bios.bin").apply{writeText("untouched")}
            val save=File(root,"saves/game.sav").apply{parentFile!!.mkdirs();writeText("saved")}
            val found=DsPlaceholderRecovery.find(root);assertEquals(1,found.size);assertTrue(bios.exists())
            DsPlaceholderRecovery.backUpAndRemove(root,found)
            assertFalse(bios.exists());val backup=File(root,"cache/ds-placeholder-quarantine").listFiles()!!.single();assertArrayEquals(ByteArray(16384),backup.readBytes())
            assertEquals("saved",save.readText());assertEquals("untouched",other.readText());assertTrue(DsPlaceholderRecovery.find(root).isEmpty())
        } finally { root.deleteRecursively() }
    }
    @Test fun replacementAfterConfirmationIsNeverRemoved() {
        val root=root();try {
            val bios=File(root,"system/bios7.bin").apply{parentFile!!.mkdirs();writeBytes(ByteArray(16384))}
            val found=DsPlaceholderRecovery.find(root);bios.writeBytes(ByteArray(16384){1})
            assertThrows(IllegalStateException::class.java){DsPlaceholderRecovery.backUpAndRemove(root,found)}
            assertArrayEquals(ByteArray(16384){1},bios.readBytes())
        } finally { root.deleteRecursively() }
    }
    @Test fun unconfirmedPathsCannotBeUsedForRecovery() {
        val root=root();try {
            assertThrows(IllegalStateException::class.java){DsPlaceholderRecovery.backUpAndRemove(root,listOf(DsPlaceholderRecovery.Candidate("../saves/game.sav","missing")))}
            assertThrows(IllegalArgumentException::class.java){DsPlaceholderRecovery.backUpAndRemove(root,emptyList())}
        } finally { root.deleteRecursively() }
    }
    @Test fun duplicateArtworkRequestsAreCoalescedUntilCompletion() {
        val gate=ArtworkRequestGate();assertTrue(gate.acquire("game",false));assertFalse(gate.acquire("game",false));assertFalse(gate.acquire("game",true))
        gate.finish("game",true);assertTrue(gate.acquire("game",false))
    }
    @Test fun missesCoolDownWhileForcedRefreshAndExpiryCanRetry() {
        var time=0L;val gate=ArtworkRequestGate({time},1000)
        assertTrue(gate.acquire("game",false));gate.finish("game",false);assertFalse(gate.acquire("game",false))
        assertTrue(gate.acquire("game",true));gate.finish("game",false);time=1001;assertTrue(gate.acquire("game",false))
    }
    @Test fun cancellationDoesNotCreateANegativeCacheEntry() {
        val gate=ArtworkRequestGate();assertTrue(gate.acquire("game",false));gate.finish("game",null);assertTrue(gate.acquire("game",false))
    }
    @Test fun negativeCacheHasBoundedRetentionAndIndependentKeys() {
        val gate=ArtworkRequestGate({0},1000,2)
        for(k in listOf("a","b","c")){assertTrue(gate.acquire(k,false));gate.finish(k,false)}
        assertTrue(gate.acquire("a",false));assertFalse(gate.acquire("b",false));assertTrue(gate.acquire("other",false))
    }
    @Test fun concurrentArtworkCallersHaveOneOwner() {
        val gate=ArtworkRequestGate();val wins=java.util.concurrent.atomic.AtomicInteger();val workers=(1..16).map{Thread{if(gate.acquire("game",false))wins.incrementAndGet()}}
        workers.forEach{it.start()};workers.forEach{it.join()};assertEquals(1,wins.get())
    }
}
