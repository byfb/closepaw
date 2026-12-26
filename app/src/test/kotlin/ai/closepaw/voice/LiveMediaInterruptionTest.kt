package ai.closepaw.voice

import ai.closepaw.voice.LivePlayback.MEDIA
import ai.closepaw.voice.LivePlayback.OTHER
import ai.closepaw.voice.LivePlayback.QUIET
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveMediaInterruptionTest {
    @Test fun `only active voice work can wait for media even when the user is muted`() {
        val voice = LiveVoiceState(phase = LiveVoicePhase.Active, hasPhoneTask = true)
        assertThat(voice.canWaitForMedia(true)).isTrue()
        assertThat(voice.copy(muted = true).canWaitForMedia(true)).isTrue()
        assertThat(voice.copy(hasPhoneTask = false).canWaitForMedia(true)).isFalse()
        assertThat(voice.copy(preview = true).canWaitForMedia(true)).isFalse()
        assertThat(voice.copy(phase = LiveVoicePhase.Connecting).canWaitForMedia(true)).isFalse()
        assertThat(voice.canWaitForMedia(false)).isFalse()
    }

    @Test fun `loss before player start does not end the call or open the mic between clips`() = runTest {
        val playback = MutableStateFlow(QUIET)
        val finished = async { playback.awaitMediaEnd() }
        advanceTimeBy(1_200)
        assertThat(finished.isCompleted).isFalse()
        playback.value = MEDIA
        advanceTimeBy(4_600)
        playback.value = QUIET
        advanceTimeBy(275)
        playback.value = MEDIA
        advanceTimeBy(5_000)
        assertThat(finished.isCompleted).isFalse()
        playback.value = QUIET
        advanceTimeBy(349)
        assertThat(finished.isCompleted).isFalse()
        advanceTimeBy(1)
        runCurrent()
        assertThat(finished.await()).isTrue()
        assertThat(playback.subscriptionCount.value).isEqualTo(0)
    }

    @Test fun `a player already active on focus loss is also observed`() = runTest {
        val playback = MutableStateFlow(MEDIA)
        val finished = async { playback.awaitMediaEnd() }
        advanceTimeBy(10_000)
        assertThat(finished.isCompleted).isFalse()
        playback.value = QUIET
        assertThat(finished.await()).isTrue()
    }

    @Test fun `silence alone and non media interruptions never authorize a focus request`() = runTest {
        assertThat(MutableStateFlow(QUIET).awaitMediaEnd()).isFalse()
        assertThat(MutableStateFlow(OTHER).awaitMediaEnd()).isFalse()
        val playback = MutableStateFlow(MEDIA)
        val finished = async { playback.awaitMediaEnd() }
        advanceTimeBy(2_000)
        playback.value = OTHER
        assertThat(finished.await()).isFalse()
    }

    @Test fun `an endless stream cannot leave a permanent interruption waiting forever`() = runTest {
        val playback = MutableStateFlow(MEDIA)
        assertThat(playback.awaitMediaEnd()).isFalse()
        assertThat(playback.subscriptionCount.value).isEqualTo(0)
    }

    @Test fun `hangup or system gain cancels the queued focus request and removes the observer`() = runTest {
        val playback = MutableStateFlow(MEDIA)
        var resumed = false
        val recovery = async { resumed = playback.awaitMediaEnd() }
        runCurrent()
        playback.value = QUIET
        advanceTimeBy(250)
        recovery.cancelAndJoin()
        advanceTimeBy(1_000)
        assertThat(resumed).isFalse()
        assertThat(playback.subscriptionCount.value).isEqualTo(0)
    }
}
