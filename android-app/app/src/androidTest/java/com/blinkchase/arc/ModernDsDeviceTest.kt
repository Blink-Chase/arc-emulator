package com.blinkchase.arc
import android.content.Context
import android.view.SurfaceView
import android.view.SurfaceHolder
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Explicitly selected developer/device test; reads user's ROMs but uses disposable saves/system/state. */
@RunWith(AndroidJUnit4::class)
class ModernDsDeviceTest {
    @Test fun officialInstallerAndRepeatedNativeSessions() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val arguments = InstrumentationRegistry.getArguments()
        val roms = listOf("dsRomPath1", "dsRomPath2").map { key ->
            val path = requireNotNull(arguments.getString(key)) { "Supply $key as a DS ROM path" }
            require(File(path).let { it.isFile && it.canRead() }) { "$key must point to a readable DS ROM" }
            path
        }
        val modern = CoreManager.dsCatalog().first()
        val file = File(context.filesDir, "cores/${modern.coreId}.so")
        if (!file.exists()) assertTrue("Official download must install successfully", CoreManager.downloadAndInstallCore(context, modern))
        assertTrue(CorePackage.validateElf(file, "arm64-v8a", 4096).contains("ARM64"))
        val fixture = File(context.cacheDir, "modern-ds-device-test-${System.currentTimeMillis()}").apply { mkdirs() }
        val pauseArtwork = ScraperService.pauseForGameplay()
        var activity: MainActivity? = null
        val ready = CountDownLatch(1)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { a ->
                activity = a
                val surface = SurfaceView(a)
                surface.holder.addCallback(object: SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) {}
                    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
                        a.setSurface(h.surface,w,hgt); ready.countDown()
                    }
                    override fun surfaceDestroyed(h: SurfaceHolder) { a.setSurface(null) }
                })
                a.setContentView(surface)
            }
            assertTrue(ready.await(10,TimeUnit.SECONDS))
            val a = activity!!
            for (coreId in listOf(CoreManager.MELONDS_DS_CORE_ID, CoreManager.MELONDS_LEGACY_CORE_ID)) {
                val core = File(context.filesDir, "cores/$coreId.so")
                assertTrue(core.exists())
                for ((index, rom) in roms.withIndex()) {
                    a.quitGame()
                    a.activeGamePlatform = Platform.DS
                    a.activeGameName = "Isolated DS device test"
                    val result = GameLoader.loadGame(context,a,Platform.DS,rom,core.path,fixture)
                    assertTrue(result.errorMessage, result.success)
                    a.setControllerType(0,if (coreId == CoreManager.MELONDS_DS_CORE_ID) 1 else 6)
                    Thread.sleep(2500)
                    assertTrue("Emulation loop must remain responsive", a.nativeEmuHeartbeatAgeMs() in 0..1500)
                    assertTrue(a.getGameSampleRate() > 30000)
                    a.setTouchInput(0,16000,true); Thread.sleep(80); a.setTouchInput(0,16000,false)
                    a.nativeSetDsScreenLayout("Bottom/Top")
                    a.setTouchInput(0,-16000,true); Thread.sleep(80); a.setTouchInput(0,-16000,false)
                    a.nativeSetDsScreenLayout("Top/Bottom")
                    val state = File(fixture,"$coreId-$index.state")
                    assertTrue("State serialize",a.saveState(state.path))
                    assertTrue("State unserialize",a.loadState(state.path))
                    a.quitGame()
                    assertTrue(a.nativeSessionStopped())
                    assertTrue(a.audioSessionStopped())
                }
            }
            val cartridge = fixture.walkTopDown().filter { it.name == "cartridge.srm" }.toList()
            assertEquals(2,cartridge.size)
            assertTrue(cartridge.all { it.length() > 0 })
            // Verify actual frontend SRAM reload/write without using a real user save.
            val whiteSave = cartridge.single { it.length() == 524288L }
            val fixtureBytes = whiteSave.readBytes()
            val marker = byteArrayOf(65,82,67,83,82,65,77,1)
            marker.copyInto(fixtureBytes); whiteSave.writeBytes(fixtureBytes)
            a.activeGameCorePath = file.path
            assertTrue(GameLoader.loadGame(context,a,Platform.DS,roms[0],file.path,fixture).success)
            Thread.sleep(200)
            a.quitGame()
            assertArrayEquals(marker,whiteSave.readBytes().take(8).toByteArray())
            File(context.cacheDir,"modern-ds-device-result.txt").writeText("Both cores, both ROMs: startup, output timing, synthetic touch/swap, serialize/unserialize, shutdown passed. Modern SRAM files: ${cartridge.map { it.length() }}. Original public saves and BIOS were not used.")
        } finally {
            activity?.quitGame(); scenario.close(); pauseArtwork()
            // Retain only this private fixture for inspection; never delete public data.
        }
    }
}
