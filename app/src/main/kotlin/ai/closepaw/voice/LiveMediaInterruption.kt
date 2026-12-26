package ai.closepaw.voice

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull

/** Only a phone task in this call can have started playback on the user's behalf. */
internal fun LiveVoiceState.canWaitForMedia(workerRunning: Boolean): Boolean =
    phase == LiveVoicePhase.Active && !preview && hasPhoneTask && workerRunning

internal enum class LivePlayback { QUIET, MEDIA, OTHER }

/**
 * A player can request permanent focus before it starts, and Android will never
 * send GAIN when it finishes. Require observed media followed by stable silence.
 * A competing call, a stalled player or an unrelated focus loss isn't a cue to resume.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun Flow<LivePlayback>.awaitMediaEnd(): Boolean {
    var sawMedia = false
    return withTimeoutOrNull(5 * 60_000L) {
        distinctUntilChanged().transformLatest { playback ->
            when {
                playback == LivePlayback.MEDIA -> sawMedia = true
                !sawMedia -> {
                    delay(2_500) // Allow the player to prepare after requesting focus.
                    emit(false)
                }
                playback == LivePlayback.OTHER -> emit(false)
                else -> {
                    delay(350) // Do not open the mic between back-to-back clips.
                    emit(true)
                }
            }
        }.first()
    } ?: false
}

internal fun AudioManager.playbackChanges(): Flow<LivePlayback> = callbackFlow {
    val listener = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            trySend(configs.playback())
        }
    }
    registerAudioPlaybackCallback(listener, Handler(Looper.getMainLooper()))
    try {
        // Registration does not replay audio that started before the focus callback.
        trySend(activePlaybackConfigurations.playback())
        awaitClose()
    } finally {
        unregisterAudioPlaybackCallback(listener)
    }
}

private fun List<AudioPlaybackConfiguration>.playback(): LivePlayback = when {
    isEmpty() -> LivePlayback.QUIET
    all { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA } -> LivePlayback.MEDIA
    else -> LivePlayback.OTHER
}

internal fun AudioManager.canResumeLiveAudio(): Boolean =
    (mode == AudioManager.MODE_NORMAL || mode == AudioManager.MODE_IN_COMMUNICATION) &&
        activePlaybackConfigurations.isEmpty()
