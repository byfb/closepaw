package ai.closepaw.ui.overlay.model

/**
 * CapsuleMode — the single source of truth for Smart Capsule UI.
 *
 * One value drives the entire capsule rendering.
 * No boolean soup, no ambient state, no side channels.
 * You look at the mode, you know exactly what to draw.
 */
sealed interface CapsuleMode {

    val hasActiveTask: Boolean
        get() = when (this) {
            is Running, is TakeoverPending, is Takeover,
            is WaitingForInput, is WaitingForAction, is WaitingForApproval -> true
            is Done, is Error, Hidden -> false
        }

    /** Agent is actively executing. Shows thought + controls. */
    data class Running(val thought: String) : CapsuleMode

    /** User requested takeover, waiting for current action to finish. */
    data class TakeoverPending(val lastThought: String) : CapsuleMode

    /** User has control. Agent paused. Shows dimmed thought + [Resume][Stop]. */
    data class Takeover(val lastThought: String) : CapsuleMode

    /** The worker is waiting for the user to answer this specific question. */
    data class WaitingForInput(val question: String, val callId: String, val byVoice: Boolean = false) : CapsuleMode

    /** Agent asked user to do something on phone. Capsule expanded. */
    data class WaitingForAction(val instruction: String, val callId: String) : CapsuleMode

    /** Agent needs user approval to operate an app. Shows Always/Session/Reject buttons. */
    data class WaitingForApproval(
        val callId: String,
        val description: String,  // action description for logs/traces, not prompt copy
        val appLabel: String,     // "Chrome" (resolved from packageName)
        val packageName: String,  // package that owns the app-level approval
        val reason: String        // policy reason for logs/traces, not prompt copy
    ) : CapsuleMode

    /** Task completed successfully. Auto-hides after 3s. */
    data class Done(val message: String) : CapsuleMode

    /** Error occurred. Stays until dismissed. */
    data class Error(val message: String) : CapsuleMode

    /** No active task. Capsule hidden. */
    data object Hidden : CapsuleMode
}
