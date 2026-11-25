package com.blinkchase.arc

import androidx.compose.runtime.Composable

/** Release builds contain no testing controls, JNI declarations or crash triggers. */
@Composable
fun DeveloperTesting(inGame: Boolean = false) = Unit
