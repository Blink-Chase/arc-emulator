package com.blinkchase.arc

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun ArtworkUpdateStatus() {
    val update by ScraperService.updateStatus.collectAsState()
    val paused by ScraperService.gameplayPaused.collectAsState()
    update?.takeUnless { it.dismissed }?.let {
        ArtworkStatusCard(it, paused) { ScraperService.dismissUpdate(it.id) }
    }
}

@Composable
internal fun ArtworkStatusCard(update: ArtworkUpdate, gameplayPaused: Boolean = false, onDismiss: () -> Unit) {
    val paused = update.running && gameplayPaused
    val title = when {
        paused -> "Artwork paused during gameplay"
        update.phase == ArtworkPhase.CHECKING -> "Checking artwork"
        update.phase == ArtworkPhase.OFFLINE -> "Waiting for internet"
        update.phase == ArtworkPhase.DEFERRED && update.rateLimited -> "Artwork provider is busy"
        update.phase == ArtworkPhase.DEFERRED -> "Artwork update incomplete"
        update.phase == ArtworkPhase.COMPLETE && update.unavailable == 0 -> "Artwork updated"
        update.phase == ArtworkPhase.COMPLETE -> "Artwork update incomplete"
        update.running && update.retryAttempt > 1 -> "Retrying artwork"
        else -> "Updating artwork"
    }
    val activity = when {
        paused -> "Updates will resume when you leave the game"
        update.phase == ArtworkPhase.CHECKING -> "Looking for missing game covers"
        update.phase == ArtworkPhase.PREPARING -> "Preparing artwork downloads"
        update.phase == ArtworkPhase.CATALOGUE -> "Retrieving the Libretro GitHub catalogue"
        update.phase == ArtworkPhase.FALLBACK -> "Trying ${update.provider?.label ?: "another provider"}"
        update.phase == ArtworkPhase.UPDATING -> "Downloading from ${update.provider?.label ?: "artwork providers"}"
        update.remaining > 0 && !update.running -> listOfNotNull(
            "${update.coversAvailable} of ${update.libraryCount} covers available",
            "${update.remaining} covers remaining",
            (if (update.unavailable == 1) "1 cover could not be found" else "${update.unavailable} covers could not be found")
                .takeIf { update.unavailable > 0 },
            "ScreenScraper setup required for ${update.authentication}".takeIf { update.authentication > 0 },
            "Some requests will be retried later".takeIf { update.waitingToRetry > 0 },
            "Refresh your library to try again".takeIf { update.waitingToRetry == 0 && update.remaining > update.authentication + update.unavailable }
        ).joinToString("\n")
        else -> listOfNotNull(
            "${update.downloaded} downloaded".takeIf { update.downloaded > 0 },
            "${update.local} local covers found".takeIf { update.local > 0 },
            "${update.unavailable} unavailable".takeIf { update.unavailable > 0 }
        ).joinToString(" · ")
    }
    Card(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp).fillMaxWidth()
            .testTag("artwork-update-status"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(start = 14.dp, end = 10.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Dismiss artwork status") }
            }
            Text(activity, style = MaterialTheme.typography.bodySmall)
            if (update.running && update.retryAttempt > 1 && !paused) {
                Text("Attempt ${update.retryAttempt} of 3", style = MaterialTheme.typography.labelSmall)
            }
            if (update.running) {
                Spacer(Modifier.height(8.dp))
                val total = update.total
                if (total != null && total > 0) {
                    LinearProgressIndicator(
                        progress = { (update.processed.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${update.processed} of $total games processed", style = MaterialTheme.typography.labelSmall)
                        Text("${update.percent}%", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
