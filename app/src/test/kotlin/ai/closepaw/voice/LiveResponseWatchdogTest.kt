package ai.closepaw.voice

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class LiveResponseWatchdogTest {
    private fun event(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test fun `speech just after delegated playback is monitored before the replying label clears`() {
        val watch = LiveResponseWatchdog()
        val playback = PlaybackActivity()
        val mic = MicrophoneActivity()
        val sound = byteArrayOf(0, 8)
        val silent = byteArrayOf(0, 0)
        val active = LiveVoiceState(phase = LiveVoicePhase.Active, speaking = true, hasPhoneTask = true)
        watch.event(event("""{"type":"delegation.created"}"""), 0)
        watch.playback()
        fun capture(data: ByteArray, now: Long) {
            mic.accept(data, now, playback.possibleEcho(now))?.let {
                if (active.canReceiveSpeech) watch.microphone(it, now)
            }
        }
        for (now in 0L..1_000L step 10L) {
            playback.accept(sound, now)
            capture(sound, now)
        }
        // Speaker leakage is not a new user command.
        assertThat(mic.accept(silent, 1_100, playback.possibleEcho(1_100))).isNull()
        for (now in 1_150L..1_650L step 10L) {
            assertThat(playback.accept(silent, now)).isNull()
            capture(sound, now)
        }
        assertThat(playback.accept(silent, 1_800)).isFalse()
        capture(silent, 2_500)
        assertThat(watch.expired(32_499)).isFalse()
        assertThat(watch.expired(32_500)).isTrue()
        watch.event(event("""{"type":"delegation.created"}"""), 32_501)
        assertThat(watch.expired(70_000)).isFalse()
    }

    @Test fun `silent frames keep the call healthy but a dead recorder cannot wait forever`() {
        val watch = LiveResponseWatchdog()
        for (now in 1_000L..90_000L step 1_000L) {
            assertThat(watch.captureStalled(now, now - 10)).isFalse()
        }
        watch.microphone(true, 90_000)
        assertThat(watch.captureStalled(97_999, 90_000)).isFalse()
        assertThat(watch.captureStalled(98_000, 90_000)).isTrue()
        watch.reset()
        assertThat(watch.captureStalled(200_000, 90_000)).isFalse()
        assertThat(watch.captureStalled(208_000, 207_999)).isFalse()
    }

    @Test fun `quiet listening and phone work do not time out`() {
        val watch = LiveResponseWatchdog()
        assertThat(watch.expired(3_600_000)).isFalse()
        watch.microphone(true, 0); watch.microphone(false, 1000)
        watch.event(event("""{"type":"delegation.created"}"""), 2000)
        assertThat(watch.expired(3_600_000)).isFalse()
    }

    @Test fun `speech without any server event has a bounded response wait`() {
        val watch = LiveResponseWatchdog()
        watch.microphone(true, 0)
        assertThat(watch.expired(60_000)).isFalse()
        watch.microphone(false, 60_000)
        assertThat(watch.expired(89_999)).isFalse()
        assertThat(watch.expired(90_000)).isTrue()
    }

    @Test fun `transcribed speech and absent reply also time out`() {
        val watch = LiveResponseWatchdog()
        watch.event(event("""{"type":"turn.done","turn":{"role":"user","transcript":"Hello"}}"""), 0)
        assertThat(watch.expired(30_000)).isTrue()
        watch.event(event("""{"type":"output_transcript.added","item":{"text":"Hi"}}"""), 30_001)
        assertThat(watch.expired(100_000)).isFalse()
    }

    @Test fun `playback and mute reset outstanding wait`() {
        val watch = LiveResponseWatchdog()
        watch.microphone(true, 0); watch.microphone(false, 1000)
        watch.playback()
        assertThat(watch.expired(100_000)).isFalse()
        watch.microphone(true, 100_000); watch.microphone(false, 101_000)
        watch.reset()
        assertThat(watch.expired(200_000)).isFalse()
    }

    @Test fun `short noise does not count as speech`() {
        val mic = MicrophoneActivity()
        val sound = byteArrayOf(0, 8).let { sample -> ByteArray(480) { sample[it % 2] } }
        assertThat(mic.accept(sound, 0)).isNull()
        assertThat(mic.accept(ByteArray(480), 1000)).isNull()
        assertThat(mic.accept(sound, 2000)).isNull()
        assertThat(mic.accept(sound, 2300)).isTrue()
        assertThat(mic.accept(ByteArray(480), 3200)).isFalse()
    }
}
