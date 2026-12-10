package com.blinkchase.arc
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class RomScanUiTest {
    @get:Rule val compose = createComposeRule()
    @Test fun configuredPathsRemainVisibleAndFolderRemovalIsExplicitAndNonDestructive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("rom-scan-ui-test", Context.MODE_PRIVATE)
        val root = File(context.cacheDir,"rom-scan-ui-test").apply { mkdirs() }
        val first = File(root,"First").apply { mkdirs() }
        val second = File(root,"Second").apply { mkdirs() }
        try {
            prefs.edit().putInt(MainActivity.KEY_SCAN_MODE,1)
                .putString(RomDirectories.ACCESS_METHOD, "saf")
                .putStringSet(MainActivity.KEY_CUSTOM_PATHS,setOf(first.path, second.path)).commit()
            var scans = 0
            compose.setContent { MaterialTheme { RomScanSettings(prefs, { scans++ }, {}) } }
            compose.waitUntil(5000) { compose.onAllNodesWithText(first.path).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(first.path).assertIsDisplayed()
            compose.onNodeWithText(second.path).assertExists()
            compose.onAllNodesWithText("Remove Folder").onFirst().performClick()
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle { assertEquals(setOf(first.path, second.path), RomDirectories.configured(prefs).toSet()) }
            compose.onAllNodesWithText("Remove Folder").onFirst().performClick()
            compose.onNodeWithText("Remove", ignoreCase = false).performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText("Remove Folder").fetchSemanticsNodes().size == 1 }
            val remaining = RomDirectories.configured(prefs).single()
            compose.onNodeWithText(remaining).assertExists()
            prefs.edit().putString(RomDirectories.ACCESS_METHOD, "direct").commit()
            compose.onNodeWithText("Rescan Library").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(1, scans)
                assertEquals(listOf(remaining), RomDirectories.configured(prefs))
                assertTrue(first.isDirectory)
                assertTrue(second.isDirectory)
            }
        } catch (failure: Throwable) {
            android.util.Log.e("ArcUiTest", "Selections=" + RomDirectories.configured(prefs) + " tree=" + compose.onRoot().printToString())
            throw failure
        } finally { prefs.edit().clear().commit(); root.deleteRecursively() }
    }
}
