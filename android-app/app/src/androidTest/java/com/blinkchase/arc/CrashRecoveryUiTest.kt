package com.blinkchase.arc

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** UI fixtures only: never crashes a process or manufactures persistent history. */
class CrashRecoveryUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun simpleHasOnlyTwoReportActionsAndTopRightDismissWithoutTrace() {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val previous = prefs.getBoolean(RECOVERY_ADVANCED, false)
        prefs.edit().putBoolean(RECOVERY_ADVANCED, false).commit()
        try {
            var dismissed = 0
            val fixture = JSONObject().put("id", "ui-fixture-only")
                .put("diagnosticTestId", "ui-test").put("status", "Unexpected Exit (unverified)")
                .put("checkpoint", "fixture_checkpoint_ok")
            compose.setContent { MaterialTheme { CrashRecoveryDialog(fixture, onDismiss = { dismissed++ }) } }
            compose.onNodeWithText("Diagnostic Test Crash").assertExists()
            compose.onNodeWithText("Copy Report").assertExists()
            compose.onNodeWithText("Share Report").assertExists()
            compose.onNodeWithText("View Details").assertDoesNotExist()
            compose.onNodeWithText("Dismiss").assertDoesNotExist()
            compose.onNodeWithContentDescription("Dismiss recovery popup").assertExists()
            compose.onNodeWithContentDescription("Dismiss recovery popup").performClick()
            compose.runOnIdle { assertEquals(1, dismissed) }
        } finally { prefs.edit().putBoolean(RECOVERY_ADVANCED, previous).commit() }
    }

    @Test fun advancedPreferenceShowsTheFourActionGridWithoutTrace() {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val previous = prefs.getBoolean(RECOVERY_ADVANCED, false)
        prefs.edit().putBoolean(RECOVERY_ADVANCED, true).commit()
        try {
            var dismissed = 0
            val fixture = JSONObject().put("id", "advanced-ui-fixture-only")
                .put("diagnosticTestId", "ui-test").put("status", "Unexpected Exit (unverified)")
            compose.setContent { MaterialTheme { CrashRecoveryDialog(fixture, onDismiss = { dismissed++ }) } }
            compose.onNodeWithText("Copy Report").assertExists()
            compose.onNodeWithText("Share Report").assertExists()
            compose.onNodeWithText("View Details").assertExists()
            compose.onNodeWithText("Dismiss").performClick()
            compose.runOnIdle { assertEquals(1, dismissed) }
        } finally { prefs.edit().putBoolean(RECOVERY_ADVANCED, previous).commit() }
    }

    @Test fun cancellingRealCrashConfirmationDoesNotArmATestAndPreviewStaysTransient() {
        val before = Diagnostics.sessions().map { it.toString() }
        compose.setContent { MaterialTheme { DeveloperTesting() } }
        compose.onNodeWithText("Simulate Native Crash").performClick()
        compose.onNodeWithText("Simulate native SIGABRT?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Simulate Java Crash").performClick()
        compose.onNodeWithText("Simulate uncaught Java exception?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Preview Recovery Popup").performClick()
        compose.onNodeWithText("Recovery Popup Preview").assertExists()
        compose.onNodeWithContentDescription("Dismiss recovery popup").performClick()
        compose.runOnIdle { assertEquals(before, Diagnostics.sessions().map { it.toString() }) }
    }
}
