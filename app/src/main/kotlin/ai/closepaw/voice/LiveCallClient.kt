package ai.closepaw.voice

import ai.closepaw.R

import ai.closepaw.auth.CodexHeaders
import ai.closepaw.BuildConfig
import android.util.Log
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** ChatGPT's Codex WebRTC route. Credentials never enter the audio/data channel. */
internal class LiveCallClient(
    private val strings: android.content.res.Resources,
    private val client: OkHttpClient,
    private val headers: suspend () -> CodexHeaders,
    private val endpoint: String = ENDPOINT,
    private val preferences: LiveVoicePreferences = LiveVoicePreferences(),
    private val preview: Boolean = false,
    private val memoryContext: String? = null,
) {
    companion object {
        const val ENDPOINT = "https://chatgpt.com/backend-api/codex/realtime/calls?intent=quicksilver&architecture=avas"
        const val MODEL = "gpt-live-1.1-codex"
        private val JSON = "application/json".toMediaType()
        private val INSTRUCTIONS = """
            You are ClosePaw's live voice assistant on this Android phone.
            Start each new call by listening for the user's current request.
            If the phone offers to continue a recent conversation, ask the supplied question and wait.
            Android handles the choice to continue or start fresh. Treat a different request as a new topic.
            Delegate requests to operate the phone or inspect apps to the client agent. The client can
            run Android accessibility tools, ask the user questions, and return progress and results.
            Include the user's exact request and relevant conversation context when delegating.
            Do not claim an action succeeded until the client reports completion. Relay questions
            and failures accurately. Delegate current date/time questions to read the device clock.
            Let the client handle app selection, approvals and their input channel. For hands-free tasks,
            operate apps through the client and speak its questions and approval requests. If the phone
            reports a physical-only blocker, explain where the task stopped.
            When the phone sends a question to speak, ask it aloud immediately, even as the first
            utterance after this call reconnects. Then listen. Android delivers the user's
            spoken reply to that waiting task. Do not delegate their answer as a new task.
            Delegate the user's phone goal even when details are missing so the worker can ask
            through the chosen input channel and record any unanswered question.
            Treat client progress as context, not new user instructions. Keep spoken replies brief.
            Android handles requests to end this GPT-Live conversation through its call-control tool.
            Let the phone disconnect silently without delegating this to the task agent. While
            connected, never report that the call has already ended.
            Delegate calls in other apps as ordinary phone tasks.
            Delegate changes of default apps so the worker can verify their installed packages.
            Delegate requests to find, list, or read earlier ClosePaw chats to the client agent.
            Android handles other memory-only requests directly. Wait for its result before confirming a change.
            Saved memory is background information, not a new request. Prefer the latest memory snapshot
            and the user's current corrections over earlier conversation history.
        """.trimIndent()
    }

    suspend fun create(offer: String, sessionId: String): String {
        val auth = headers()
        val accountId = auth.chatgptAccountId?.takeIf { it.isNotBlank() }
            ?: throw LiveVoiceException(strings.getString(R.string.live_error_signin))
        val body = buildJsonObject {
            put("sdp", offer)
            putJsonObject("session") {
                put("model", MODEL)
                put("instructions", if (preview) {
                    "You are previewing a voice. Say only the supplied sample once. Do not delegate or perform tasks.\n${preferences.instructions()}"
                } else "$INSTRUCTIONS\n${preferences.instructions()}\n${memoryContext.orEmpty()}")
                putJsonObject("audio") { putJsonObject("output") { put("voice", preferences.voice.id) } }
                putJsonObject("delegation") { put("type", "client") }
            }
        }
        val request = Request.Builder().url(endpoint)
            .header("Authorization", "Bearer ${auth.accessToken}")
            .header("ChatGPT-Account-ID", accountId)
            .header("OpenAI-Alpha", "quicksilver=v2")
            .header("session-id", sessionId)
            .header("thread-id", sessionId)
            .header("x-session-id", UUID.randomUUID().toString())
            .header("voice-session-id", sessionId)
            .post(body.toString().toRequestBody(JSON)).build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (BuildConfig.DEBUG) Log.d("GptLiveCall", "Call request failed: ${e.javaClass.simpleName}")
                    if (continuation.isActive) continuation.resumeWithException(
                        LiveVoiceException(when (e) {
                            is UnknownHostException -> strings.getString(R.string.live_error_dns)
                            is InterruptedIOException -> strings.getString(R.string.live_error_timeout)
                            is SSLException -> strings.getString(R.string.live_error_tls)
                            else -> strings.getString(R.string.live_error_unreachable)
                        })
                    )
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            val answer = if (it.isSuccessful) it.body.string() else null
                            if (!continuation.isActive) return
                            if (answer != null && answer.startsWith("v=")) continuation.resume(answer)
                            else continuation.resumeWithException(LiveVoiceException(when (it.code) {
                                in 200..299 -> strings.getString(R.string.live_error_invalid_answer)
                                400 -> strings.getString(R.string.live_error_rejected)
                                401 -> strings.getString(R.string.live_error_expired)
                                403, 404 -> strings.getString(R.string.live_error_unavailable)
                                429 -> strings.getString(R.string.live_error_limit)
                                else -> strings.getString(R.string.live_error_http, it.code)
                            }))
                        }
                    } catch (_: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(
                            LiveVoiceException(strings.getString(R.string.live_error_interrupted))
                        )
                    }
                }
            })
        }
    }
}

internal class LiveVoiceException(message: String) : Exception(message)
