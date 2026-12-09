package com.xiaomieyes.rear

enum class EyeMood {
    IDLE,
    WORKING,
    COMPLETED,
    NEEDS_ACTION;

    companion object {
        fun fromWire(raw: String?): EyeMood = when (raw?.lowercase()?.trim()) {
            "working", "busy" -> WORKING
            "completed", "done" -> COMPLETED
            "needs_action", "attention", "waiting" -> NEEDS_ACTION
            else -> IDLE
        }
    }
}

data class PendingInteraction(
    val id: String,
    val source: String,
    val sessionId: String = "",
    val sessionLabel: String = "",
    val kind: String,
    val interactiveModal: Boolean = false,
    val commandApproval: Boolean = false,
    val title: String,
    val content: String,
    val options: List<String>,
    val time: String,
    val retryHint: String = "",
    val suppressVibrate: Boolean = false,
)

data class ReplyAck(
    val ok: Boolean,
    val delivered: Boolean = ok,
    val verified: Boolean = false,
    val verifying: Boolean = false,
    val alreadyResolved: Boolean = false,
    val needsRetry: Boolean = false,
    val interactionId: String? = null,
    val message: String,
)

data class EyeConfig(
    val offsetX: Float = 0.0f,
    val offsetY: Float = 0.0f,
    val scale: Float = 1.0f,
    val eyeGap: Float = 1.0f,
    val rotation: Int = 0,
    val brightness: Float = 0.72f,
    val burnInShift: Boolean = true,
    val showAppLogo: Boolean = true,
    val logoX: Float = 0.06f,
    val logoY: Float = 0.08f,
    val logoScale: Float = 1.0f,
)

data class ConnectionState(
    val connected: Boolean = false,
    val serverHost: String = "",
    val serverPort: Int = 18765,
    val statusText: String = "正在局域网搜索电脑...",
    val mood: EyeMood = EyeMood.IDLE,
    val displaySources: List<String> = emptyList(),
    val pendingInteraction: PendingInteraction? = null,
    val pendingInteractions: List<PendingInteraction> = emptyList(),
    val lastReplyFeedback: String = "",
    val lastReplyAck: ReplyAck? = null,
    val config: EyeConfig = EyeConfig(),
)
