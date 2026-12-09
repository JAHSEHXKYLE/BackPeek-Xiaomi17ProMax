package com.xiaomieyes.rear

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Shared singleton Wi-Fi LAN client (UDP auto-discovery + WebSocket auto-reconnect).
 * - Syncs EyeMood, active agent logos, pending human-action prompts, and live calibration config.
 * - Triggers hardware X-axis linear motor vibration on task completion & human-action prompts.
 * - Sends user text/option replies back to Antigravity or Codex over LAN.
 */
object LanClient {
    private const val PREFS = "rear_eyes_prefs"
    private const val KEY_HOST = "pc_host"
    private const val KEY_PORT = "pc_port"
    private const val UDP_PORT = 18766
    private const val DISCOVERY_MAGIC = "DISCOVER_XIAOMI_REAR_EYES"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(ConnectionState) -> Unit>()
    private val replyAckListeners = CopyOnWriteArraySet<(ReplyAck) -> Unit>()

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(12, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var started = false

    @Volatile
    private var currentWs: WebSocket? = null

    @Volatile
    private var state = ConnectionState()

    @Volatile
    private var manualHost: String = ""

    @Volatile
    private var manualPort: Int = 18765

    private val vibratedInteractionIds = LinkedHashSet<String>()

    private var reconnectRunnable: Runnable? = null

    fun ensureStarted(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            val prefs = appContext!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            manualHost = prefs.getString(KEY_HOST, "")?.trim() ?: ""
            manualPort = prefs.getInt(KEY_PORT, 18765)
            state = state.copy(serverHost = manualHost, serverPort = manualPort)
        }
        if (started) return
        started = true
        startUdpDiscoveryLoop()
        if (manualHost.isNotBlank()) {
            connectWebSocket(manualHost, manualPort)
        }
    }

    fun getState(): ConnectionState = state

    fun addListener(listener: (ConnectionState) -> Unit) {
        listeners.add(listener)
        mainHandler.post { listener(state) }
    }

    fun removeListener(listener: (ConnectionState) -> Unit) {
        listeners.remove(listener)
    }

    fun addReplyAckListener(listener: (ReplyAck) -> Unit) {
        replyAckListeners.add(listener)
    }

    fun removeReplyAckListener(listener: (ReplyAck) -> Unit) {
        replyAckListeners.remove(listener)
    }

    fun connectTo(host: String, port: Int = 18765) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return
        manualHost = cleanHost
        manualPort = port
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
            ?.putString(KEY_HOST, cleanHost)
            ?.putInt(KEY_PORT, port)
            ?.apply()
        updateState(
            state.copy(
                serverHost = cleanHost,
                serverPort = port,
                statusText = "正在连接 $cleanHost:$port ...",
            )
        )
        connectWebSocket(cleanHost, port)
    }

    fun setLocalPreviewMood(mood: EyeMood, sources: List<String>? = null) {
        val nextSources = sources ?: when (mood) {
            EyeMood.IDLE -> emptyList()
            else -> listOf("antigravity")
        }
        val nextInteraction = if (mood == EyeMood.NEEDS_ACTION) {
            PendingInteraction(
                id = "local-${System.currentTimeMillis()}",
                source = nextSources.firstOrNull() ?: "antigravity",
                sessionId = "local-preview",
                sessionLabel = "本地预览",
                kind = "question",
                interactiveModal = true,
                commandApproval = false,
                title = "本地测试：智能体有疑问等待你的回复",
                content = "测试模拟：智能体已准备好下一步方案，请确认希望执行哪一项？\n1. 继续执行并构建最新 APK\n2. 仅保留当前修改\n3. 先暂停等待指令",
                options = listOf("1. 继续执行并构建最新 APK", "2. 仅保留当前修改", "3. 先暂停等待指令"),
                time = "本地测试",
            )
        } else {
            null
        }
        updateState(
            state.copy(
                mood = mood,
                displaySources = nextSources,
                pendingInteraction = nextInteraction,
                pendingInteractions = listOfNotNull(nextInteraction),
            )
        )
    }

    fun sendReply(
        source: String,
        text: String,
        interactionId: String? = null,
        autoSubmit: Boolean = true,
        optionIndex: Int? = null,
        pressEnterOnly: Boolean = false,
    ) {
        val clean = text.trim()
        if (!pressEnterOnly && clean.isEmpty()) return
        val payload = JSONObject().apply {
            put("type", "reply")
            put("source", source)
            put("text", clean)
            if (interactionId != null) put("interactionId", interactionId)
            put("autoSubmit", autoSubmit)
            if (optionIndex != null && optionIndex >= 0) put("optionIndex", optionIndex)
            if (pressEnterOnly) put("pressEnterOnly", true)
        }

        val ws = currentWs
        if (ws != null && state.connected && ws.send(payload.toString())) {
            return
        }

        // HTTP fallback if WS is mid-reconnect
        val host = state.serverHost.ifBlank { manualHost }
        val port = if (state.serverPort > 0) state.serverPort else manualPort
        if (host.isBlank()) {
            notifyReplyAck(
                ReplyAck(
                    ok = false,
                    delivered = false,
                    needsRetry = true,
                    interactionId = interactionId,
                    message = "尚未连接到电脑，请确认手机和电脑在同一 Wi-Fi",
                )
            )
            return
        }
        thread(isDaemon = true, name = "rear-http-reply") {
            try {
                val req = Request.Builder()
                    .url("http://$host:$port/api/reply")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                okHttp.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val obj = runCatching { JSONObject(body) }.getOrNull()
                    if (obj != null) {
                        notifyReplyAck(parseReplyAck(obj, interactionId))
                    } else {
                        val ok = resp.isSuccessful
                        notifyReplyAck(
                            ReplyAck(
                                ok = ok,
                                delivered = ok,
                                needsRetry = !ok,
                                interactionId = interactionId,
                                message = if (ok) "回复已发送到电脑" else "发送失败 (${resp.code})",
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                notifyReplyAck(
                    ReplyAck(
                        ok = false,
                        delivered = false,
                        needsRetry = true,
                        interactionId = interactionId,
                        message = "发送失败: ${e.message}",
                    )
                )
            }
        }
    }

    fun dismissInteraction(interactionId: String? = null, dismissAll: Boolean = false) {
        val payload = JSONObject().apply {
            put("type", "dismiss_interaction")
            if (interactionId != null) put("interactionId", interactionId)
            if (dismissAll) put("all", true)
        }
        currentWs?.send(payload.toString())
        val remaining = when {
            dismissAll -> emptyList()
            interactionId != null -> state.pendingInteractions.filter { it.id != interactionId }
            else -> state.pendingInteractions.drop(1)
        }
        val nextHead = remaining.firstOrNull()
        val nextMood = when {
            nextHead != null -> EyeMood.NEEDS_ACTION
            state.mood == EyeMood.NEEDS_ACTION -> EyeMood.IDLE
            else -> state.mood
        }
        updateState(
            state.copy(
                pendingInteraction = nextHead,
                pendingInteractions = remaining,
                mood = nextMood,
            )
        )
    }

    private fun parseReplyAck(obj: JSONObject, fallbackId: String? = null): ReplyAck {
        val ok = obj.optBoolean("ok", false)
        val delivered = obj.optBoolean("delivered", ok)
        val verified = obj.optBoolean("verified", false)
        val verifying = obj.optBoolean("verifying", false)
        val alreadyResolved = obj.optBoolean("alreadyResolved", false)
        val needsRetry = obj.optBoolean("needsRetry", !delivered && !alreadyResolved)
        val intId = obj.optString("interactionId", "").ifBlank { fallbackId ?: "" }.ifBlank { null }
        val msg = obj.optString("message", "").ifBlank { if (ok) "已处理回复" else "投递失败" }
        return ReplyAck(
            ok = ok,
            delivered = delivered,
            verified = verified,
            verifying = verifying,
            alreadyResolved = alreadyResolved,
            needsRetry = needsRetry,
            interactionId = intId,
            message = msg,
        )
    }

    private fun parsePendingInteraction(obj: JSONObject): PendingInteraction {
        val opts = mutableListOf<String>()
        val optsArr = obj.optJSONArray("options")
        if (optsArr != null) {
            for (i in 0 until optsArr.length()) {
                val s = optsArr.optString(i).trim()
                if (s.isNotEmpty()) opts.add(s)
            }
        }
        return PendingInteraction(
            id = obj.optString("id"),
            source = obj.optString("source", "antigravity"),
            sessionId = obj.optString("sessionId", ""),
            sessionLabel = obj.optString("sessionLabel", ""),
            kind = obj.optString("kind", "question"),
            interactiveModal = obj.optBoolean("interactiveModal", false),
            commandApproval = obj.optBoolean("commandApproval", false),
            title = obj.optString("title", "智能体需要你的操作"),
            content = obj.optString("content", ""),
            options = opts,
            time = obj.optString("time", ""),
            retryHint = obj.optString("retryHint", ""),
            suppressVibrate = obj.optBoolean("suppressVibrate", false),
        )
    }

    private fun notifyReplyAck(ack: ReplyAck) {
        state = state.copy(lastReplyFeedback = ack.message, lastReplyAck = ack)
        mainHandler.post {
            for (l in replyAckListeners) l(ack)
            for (l in listeners) l(state)
        }
    }

    private fun updateState(newState: ConnectionState) {
        val prevState = state
        state = newState
        appContext?.let { ctx ->
            // 1) Hardware linear motor vibration on COMPLETED edge transition
            if (prevState.mood != EyeMood.COMPLETED && newState.mood == EyeMood.COMPLETED) {
                HapticFeedbackHelper.vibrateTaskCompleted(ctx)
            }
            // 2) Distinct tactile knock whenever ANY brand-new human-action prompt enters the queue
            var hasFreshPrompt = false
            synchronized(vibratedInteractionIds) {
                for (item in newState.pendingInteractions) {
                    if (item.id.isNotBlank() && item.id !in vibratedInteractionIds) {
                        vibratedInteractionIds.add(item.id)
                        if (!item.suppressVibrate) {
                            hasFreshPrompt = true
                        }
                    }
                }
                while (vibratedInteractionIds.size > 80) {
                    val it = vibratedInteractionIds.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    } else break
                }
            }
            if (hasFreshPrompt && newState.mood != EyeMood.COMPLETED) {
                HapticFeedbackHelper.vibrateNeedsAction(ctx)
            }
            // 3) Sync Xiaomi Super Island & Android 16 Live Updates
            try {
                SuperIslandController.syncState(ctx, newState)
            } catch (_: Exception) {
            }
        }
        mainHandler.post {
            for (l in listeners) {
                l(newState)
            }
        }
    }

    @Synchronized
    private fun connectWebSocket(host: String, port: Int) {
        cancelReconnect()
        try {
            currentWs?.close(1000, "reconnect")
        } catch (_: Exception) {
        }
        currentWs = null

        val deviceName = try {
            URLEncoder.encode(Build.MODEL ?: "Xiaomi17ProMax", "UTF-8")
        } catch (_: Exception) {
            "Xiaomi17ProMax"
        }
        val url = "ws://$host:$port/ws?role=phone&device=$deviceName"
        val req = Request.Builder().url(url).build()

        val ws = okHttp.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== currentWs) return
                updateState(
                    state.copy(
                        connected = true,
                        serverHost = host,
                        serverPort = port,
                        statusText = "已连接电脑 ($host:$port)",
                    )
                )
                try {
                    val hello = JSONObject().apply {
                        put("type", "hello")
                        put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                    }
                    webSocket.send(hello.toString())
                } catch (_: Exception) {
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== currentWs) return
                try {
                    val obj = JSONObject(text)
                    when (obj.optString("type")) {
                        "reply_ack" -> {
                            notifyReplyAck(parseReplyAck(obj))
                        }
                        "state" -> {
                            val mood = EyeMood.fromWire(obj.optString("mood", "idle"))
                            val srcArr = obj.optJSONArray("displaySources") ?: obj.optJSONArray("activeSources")
                            val sources = mutableListOf<String>()
                            if (srcArr != null && mood != EyeMood.IDLE) {
                                for (i in 0 until srcArr.length()) {
                                    val s = srcArr.optString(i).lowercase().trim()
                                    if (s == "antigravity" || s == "codex") sources.add(s)
                                }
                            }
                            val pendingList = mutableListOf<PendingInteraction>()
                            val listArr = obj.optJSONArray("pendingInteractions")
                            if (listArr != null) {
                                for (i in 0 until listArr.length()) {
                                    val itemObj = listArr.optJSONObject(i)
                                    if (itemObj != null) {
                                        pendingList.add(parsePendingInteraction(itemObj))
                                    }
                                }
                            } else {
                                obj.optJSONObject("pendingInteraction")?.let {
                                    pendingList.add(parsePendingInteraction(it))
                                }
                            }
                            val pending = pendingList.firstOrNull()

                            val cfgObj = obj.optJSONObject("config")
                            val newCfg = if (cfgObj != null) {
                                EyeConfig(
                                    offsetX = cfgObj.optDouble("offsetX", state.config.offsetX.toDouble()).toFloat(),
                                    offsetY = cfgObj.optDouble("offsetY", state.config.offsetY.toDouble()).toFloat(),
                                    scale = cfgObj.optDouble("scale", state.config.scale.toDouble()).toFloat(),
                                    eyeGap = cfgObj.optDouble("eyeGap", state.config.eyeGap.toDouble()).toFloat(),
                                    rotation = cfgObj.optInt("rotation", state.config.rotation),
                                    brightness = cfgObj.optDouble("brightness", state.config.brightness.toDouble()).toFloat(),
                                    burnInShift = cfgObj.optBoolean("burnInShift", state.config.burnInShift),
                                    showAppLogo = cfgObj.optBoolean("showAppLogo", state.config.showAppLogo),
                                    logoX = cfgObj.optDouble("logoX", state.config.logoX.toDouble()).toFloat(),
                                    logoY = cfgObj.optDouble("logoY", state.config.logoY.toDouble()).toFloat(),
                                    logoScale = cfgObj.optDouble("logoScale", state.config.logoScale.toDouble()).toFloat(),
                                )
                            } else {
                                state.config
                            }
                            updateState(
                                state.copy(
                                    connected = true,
                                    mood = mood,
                                    displaySources = sources,
                                    pendingInteraction = pending,
                                    pendingInteractions = pendingList,
                                    config = newCfg,
                                )
                            )
                        }
                    }
                } catch (_: Exception) {
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== currentWs) return
                handleDisconnect(host, port)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== currentWs) return
                handleDisconnect(host, port)
            }
        })
        currentWs = ws
    }

    private fun handleDisconnect(host: String, port: Int) {
        updateState(
            state.copy(
                connected = false,
                statusText = "等待电脑上线 ($host:$port)...",
            )
        )
        scheduleReconnect(host, port)
    }

    private fun cancelReconnect() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    private fun scheduleReconnect(host: String, port: Int) {
        cancelReconnect()
        val r = Runnable {
            if (!state.connected && manualHost.isNotBlank()) {
                connectWebSocket(manualHost, manualPort)
            }
        }
        reconnectRunnable = r
        mainHandler.postDelayed(r, 2500L)
    }

    private fun startUdpDiscoveryLoop() {
        Thread({
            var multicastLock: WifiManager.MulticastLock? = null
            try {
                val wm = appContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wm?.createMulticastLock("rear_eyes_udp")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (_: Exception) {
            }

            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 2000
                    bind(InetSocketAddress(UDP_PORT))
                }
                val buf = ByteArray(1024)
                var lastProbeAt = 0L

                while (started) {
                    val now = System.currentTimeMillis()
                    if (!state.connected && now - lastProbeAt >= 2500L) {
                        lastProbeAt = now
                        try {
                            val probe = DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
                            val pkt = DatagramPacket(
                                probe,
                                probe.size,
                                InetAddress.getByName("255.255.255.255"),
                                UDP_PORT,
                            )
                            socket.send(pkt)
                        } catch (_: Exception) {
                        }
                    }

                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                        if (!text.startsWith("{")) continue
                        val json = JSONObject(text)
                        if (json.optString("service") != "xiaomi-rear-eyes") continue
                        val ip = json.optString("ip").ifBlank { packet.address?.hostAddress ?: "" }
                        val port = json.optInt("port", 18765)
                        if (ip.isNotBlank() && !state.connected) {
                            connectTo(ip, port)
                        }
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                try {
                    if (multicastLock?.isHeld == true) multicastLock.release()
                } catch (_: Exception) {}
            }
        }, "rear-eyes-udp-discovery").apply {
            isDaemon = true
            start()
        }
    }
}
