package ai.closepaw.ui.overlay.compose

import ai.closepaw.ui.overlay.model.CapsuleMode
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn

/** The visible chat or accessibility overlay owns the request. Detaching it releases the screen. */
internal fun Modifier.keepScreenOnWhileActive(mode: CapsuleMode, voiceRunning: Boolean): Modifier =
    if (mode.hasActiveTask || voiceRunning) keepScreenOn() else this
