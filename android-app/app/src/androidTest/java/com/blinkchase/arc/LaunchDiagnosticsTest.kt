package com.blinkchase.arc

import android.content.Context
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LaunchDiagnosticsTest {
    @Test fun recordsSuccessfulAndFailedNativeCheckpointsForTheSameLaunchId() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("arcLaunchDiagnosticFixture") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folder = File(context.cacheDir, "launch-diagnostics-fixture").apply { mkdirs() }
        val core = File(context.applicationInfo.nativeLibraryDir, "libsnes9x_libretro_android.so")
        assertTrue(core.isFile)
        val rom = File(folder, "Synthetic SNES.sfc").apply { writeBytes(syntheticLoRom()) }
        val invalid = File(folder, "invalid-core.so").apply { writeText("This is a synthetic invalid library") }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val ready = CountDownLatch(1)
        var activity: MainActivity? = null
        try {
            scenario.onActivity { main ->
                activity = main
                val surface = SurfaceView(main)
                surface.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = Unit
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        main.setSurface(holder.surface, width, height)
                        ready.countDown()
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) { main.setSurface(null) }
                })
                main.setContentView(surface)
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            val main = requireNotNull(activity)
            main.activeGameName = "Synthetic SNES"
            main.activeGamePlatform = Platform.SNES
            val result = GameLoader.loadGame(context, main, Platform.SNES, rom.absolutePath, core.absolutePath, folder)
            assertTrue(result.errorMessage, result.success)
            val journal = File(Diagnostics.currentLogPath())
            assertTrue(journal.readText().contains("CHECKPOINT rom_loaded_ok"))
            assertTrue(journal.readText().contains("CHECKPOINT core_interface_validated_ok"))
            main.quitGame()
            assertTrue(journal.readText().contains("CHECKPOINT core_teardown_completed_ok"))

            val failureJournal = File(Diagnostics.begin("SNES", "invalid-core.so", "Synthetic invalid launch"))
            main.nativeConfigureDiagnostics(failureJournal.absolutePath)
            Diagnostics.launchLog("GameScreen", "requested game=Synthetic invalid launch platform=SNES")
            val failure = main.loadCore(invalid.absolutePath)
            assertNotNull(failure)
            assertTrue(failureJournal.readText().contains("CHECKPOINT core_library_load_begin"))
            assertTrue(failureJournal.readText().contains("CHECKPOINT core_library_load_failed"))
            assertFalse(failureJournal.readText().contains("CHECKPOINT core_library_loaded_ok"))
        } finally {
            activity?.quitGame()
            scenario.close()
            folder.deleteRecursively()
        }
    }

    private fun syntheticLoRom(): ByteArray = ByteArray(32768).apply {
        // Stay in a tiny branch loop at reset. The synthetic fixture contains no game assets.
        this[0] = 0x78
        this[1] = 0x80.toByte()
        this[2] = 0xfe.toByte()
        "ARC SYNTHETIC FIXTURE".toByteArray().copyInto(this, 0x7fc0)
        this[0x7fd5] = 0x20
        this[0x7fd7] = 0x05
        this[0x7ffd] = 0x80.toByte()
        val checksum = (sumOf { it.toInt() and 255 } + 510) and 0xffff
        this[0x7fdc] = checksum.inv().toByte()
        this[0x7fdd] = (checksum.inv() ushr 8).toByte()
        this[0x7fde] = checksum.toByte()
        this[0x7fdf] = (checksum ushr 8).toByte()
    }
}
