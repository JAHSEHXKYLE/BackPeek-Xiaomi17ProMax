package com.xiaomieyes.rear

enum class EyeMood {
    IDLE,
    WORKING,
    COMPLETED;

    companion object {
        fun fromWire(raw: String?): EyeMood = when (raw?.lowercase()?.trim()) {
            "working", "busy" -> WORKING
            "completed", "done" -> COMPLETED
            else -> IDLE
        }
    }
}

data class EyeConfig(
    val offsetX: Float = 0.0f,
    val offsetY: Float = 0.0f,
    val scale: Float = 1.0f,
    val eyeGap: Float = 1.0f,
    val rotation: Int = 0,
    val brightness: Float = 0.72f,
    val burnInShift: Boolean = true,
)

data class ConnectionState(
    val connected: Boolean = false,
    val serverHost: String = "",
    val serverPort: Int = 18765,
    val statusText: String = "正在局域网搜索电脑...",
    val mood: EyeMood = EyeMood.IDLE,
    val config: EyeConfig = EyeConfig(),
)
