package com.blinkchase.arc

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CoreCardActionsTest {
    @get:Rule val compose = createComposeRule()
    @Test fun installedCardUsesStarAndUpdateDisappearsAfterSuccess() {
        val available = mutableStateOf(false)
        var installs = 0
        var removals = 0
        compose.setContent {
            MaterialTheme {
                CoreCard(
                    item = CoreManager.dsCatalog().first(),
                    isInstalled = true,
                    isDownloading = false,
                    downloadState = CoreManager.DownloadState.Idle,
                    isAnyDownloading = false,
                    updateAvailable = available.value,
                    onInstall = { installs++; available.value = false },
                    onUninstall = { removals++ }
                )
            }
        }
        compose.onNodeWithContentDescription("Recommended").assertExists()
        compose.onNodeWithText("Recommended").assertDoesNotExist()
        compose.onNodeWithText("Update").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete core").assertExists()

        compose.runOnIdle { available.value = true }
        compose.onNodeWithText("Update").assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Update").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete core").assertExists().performClick()
        compose.runOnIdle { assertEquals(1, installs); assertEquals(1, removals) }
    }
}
