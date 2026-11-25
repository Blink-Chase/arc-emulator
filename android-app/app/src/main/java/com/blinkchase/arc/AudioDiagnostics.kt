package com.blinkchase.arc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object AudioDiagnostics {
    const val PREFERENCE = "diagnostic_audio_metrics"
    internal val enabledState = MutableStateFlow(false)
    val enabled = enabledState.asStateFlow()
    internal val summaryState = MutableStateFlow("No audio sample collected. Enable, play a game, then return here.")
    val summary = summaryState.asStateFlow()
}
