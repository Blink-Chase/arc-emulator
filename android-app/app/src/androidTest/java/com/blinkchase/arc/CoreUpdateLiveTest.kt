package com.blinkchase.arc

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Opt-in live Buildbot check. Never replaces or executes an installed core. */
class CoreUpdateLiveTest {
    @Test fun latestIsCurrentDifferentFixtureIsUpdateAndMatchingFixtureClearsIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val item = CoreManager.dsCatalog().first()
        val installed = File(context.filesDir, "cores/${item.coreId}.so")
        assertTrue("Modern test core must already be installed", installed.isFile)
        assertEquals(CoreUpdateStatus.CURRENT, CoreUpdateChecker.check(context, item))
        // Repeat through the server-validator cache path.
        assertEquals(CoreUpdateStatus.CURRENT, CoreUpdateChecker.check(context, item))
        val fixture = File.createTempFile("core-update-fixture-", ".so", context.cacheDir)
        try {
            val original = installed.readBytes()
            val different = original.copyOf().also { it[9] = (it[9].toInt() xor 1).toByte() }
            fixture.writeBytes(different)
            assertEquals(CoreUpdateStatus.AVAILABLE, CoreUpdateChecker.checkInstalledFile(context, item, fixture))
            fixture.writeBytes(original)
            assertEquals(CoreUpdateStatus.CURRENT, CoreUpdateChecker.checkInstalledFile(context, item, fixture))
            assertArrayEquals(original, installed.readBytes())
        } finally { fixture.delete() }
    }
}
