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
    @Test fun pathsAreVisibleAndAccessModeDoesNotDiscardSelections() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("rom-scan-ui-test", Context.MODE_PRIVATE)
        val root = File(context.cacheDir,"rom-scan-ui-test").apply { mkdirs() }
        val first = File(root,"First").apply { mkdirs() }
        val second = File(root,"Second").apply { mkdirs() }
        try {
            prefs.edit().putInt(MainActivity.KEY_SCAN_MODE,1)
                .putStringSet(MainActivity.KEY_CUSTOM_PATHS,setOf(first.path)).commit()
            compose.setContent { MaterialTheme { RomScanSettings(prefs, {}, {}) } }
            compose.waitUntil(5000) { compose.onAllNodesWithText(first.path).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(first.path).assertIsDisplayed()
            compose.onNodeWithText("Change Folder").performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement(second.path)
            compose.waitUntil(5000) { compose.onAllNodesWithText("Use this folder").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(5000) { runCatching { compose.onNodeWithText("Use this folder").assertIsEnabled() }.isSuccess }
            compose.onNodeWithText("Use this folder").performClick()
            compose.waitUntil(5000) { RomDirectories.configured(prefs) == listOf(second.path) }
            compose.waitUntil(5000) { compose.onAllNodesWithText(second.path).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(second.path).assertExists()
            compose.onNodeWithText("Advanced → Storage Access").performScrollTo().performClick()
            compose.onNodeWithText("Storage Access Framework").performClick()
            compose.runOnIdle {
                assertEquals("saf",prefs.getString(RomDirectories.ACCESS_METHOD,null))
                assertEquals(listOf(second.path),RomDirectories.configured(prefs))
            }
            compose.onNodeWithText("Direct File Path (default)").performClick()
            compose.runOnIdle {
                assertEquals("direct",prefs.getString(RomDirectories.ACCESS_METHOD,null))
                assertEquals(listOf(second.path),RomDirectories.configured(prefs))
            }
        } catch (failure: Throwable) {
            android.util.Log.e("ArcUiTest", "Selections=" + RomDirectories.configured(prefs) + " tree=" + compose.onRoot().printToString())
            throw failure
        } finally { prefs.edit().clear().commit(); root.deleteRecursively() }
    }
}
