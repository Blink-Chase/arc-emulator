package com.blinkchase.arc

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.blinkchase.arc.db.GameDao
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun ArtworkSettings(gameDao: GameDao) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var repair by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("Recover missing or unreadable library artwork") }
    SettingsItem(title = "Repair Missing Artwork", subtitle = message) {
        if (repair != null) TextButton(onClick = { repair?.cancel(); message = "Repair cancelled" }) { Text("Cancel") }
        else Button(onClick = {
            message = "Checking library artwork…"
            repair = scope.launch {
                try {
                    val result = ScraperService.repairLibrary(context, gameDao) { current, total ->
                        message = "Checked $current of $total games"
                    }
                    message = result.message()
                } finally {
                    repair = null
                }
            }
        }) { Text("Start") }
    }

    var configured by remember { mutableStateOf(ScraperService.screenScraperConfiguration() != null) }
    var edit by remember { mutableStateOf(false) }
    SettingsItem(title = "ScreenScraper", subtitle = if (configured) "Configured for this app session"
        else "Requires an approved developer account for fallback artwork") {
        TextButton(onClick = { edit = true }) { Text("Configure") }
    }
    if (edit) ScreenScraperDialog {
        edit = false
        configured = ScraperService.screenScraperConfiguration() != null
    }
}

@Composable
private fun ScreenScraperDialog(onClose: () -> Unit) {
    val current = remember { ScraperService.screenScraperConfiguration() }
    var developer by remember { mutableStateOf(current?.developer.orEmpty()) }
    var developerPass by remember { mutableStateOf(current?.developerPassword.orEmpty()) }
    var application by remember { mutableStateOf(current?.application.orEmpty()) }
    var user by remember { mutableStateOf(current?.user.orEmpty()) }
    var userPass by remember { mutableStateOf(current?.userPassword.orEmpty()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("ScreenScraper credentials") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Enter credentials approved by ScreenScraper for your client. Arc keeps them in memory for this session.")
                OutlinedTextField(developer, { developer = it }, label = { Text("Developer ID") }, singleLine = true)
                OutlinedTextField(developerPass, { developerPass = it }, label = { Text("Developer password") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(application, { application = it }, label = { Text("Approved application name") }, singleLine = true)
                OutlinedTextField(user, { user = it }, label = { Text("User ID (optional)") }, singleLine = true)
                OutlinedTextField(userPass, { userPass = it }, label = { Text("User password (optional)") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation())
                if (current != null) TextButton(onClick = {
                    ScraperService.configureScreenScraper(null)
                    onClose()
                }) { Text("Clear credentials") }
            }
        },
        confirmButton = {
            TextButton(enabled = developer.isNotBlank() && developerPass.isNotBlank() && application.isNotBlank() &&
                user.isBlank() == userPass.isBlank(), onClick = {
                ScraperService.configureScreenScraper(
                    ScreenScraperCredentials(developer.trim(), developerPass, application.trim(), user.trim(), userPass)
                )
                onClose()
            }) { Text("Use for this session") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}
