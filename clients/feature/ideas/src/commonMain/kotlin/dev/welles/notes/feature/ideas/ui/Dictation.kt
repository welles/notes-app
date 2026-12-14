package dev.welles.notes.feature.ideas.ui

import androidx.compose.runtime.Composable

/** Starts speech input; the recognised text goes to [onText]. Null where there is none (desktop, no recogniser). */
@Composable
expect fun rememberDictation(onText: (String) -> Unit): (() -> Unit)?
