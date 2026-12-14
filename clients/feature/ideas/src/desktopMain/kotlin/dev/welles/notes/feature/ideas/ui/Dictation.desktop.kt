package dev.welles.notes.feature.ideas.ui

import androidx.compose.runtime.Composable

@Composable
actual fun rememberDictation(onText: (String) -> Unit): (() -> Unit)? = null
