package com.xiaomieyes.rear

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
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

/**
 * Shared singleton Wi-Fi LAN client (UDP auto-discovery + WebSocket auto-reconnect).
 * Zero USB data transfer required — works purely over the same Wi-Fi network.
 */
object LanClient {
    private const val PREFS = "rear_eyes_prefs"
    private const val KEY_HOST = "pc_host"
    private const val KEY_PORT = "pc_port"
    private const val UDP_PORT = 18766
    private const val DISCOVERY_MAGIC = "DISCOVER_XIAOMI_REAR_EYES"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(ConnectionState) -> Unit>()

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

    fun setLocalPreviewMood(mood: EyeMood) {
        updateState(state.copy(mood = mood))
    }

    private fun updateState(newState: ConnectionState) {
        state = newState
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
                    if (obj.optString("type") == "state") {
                        val mood = EyeMood.fromWire(obj.optString("mood", "idle"))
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
                            )
                        } else {
                            state.config
                        }
                        updateState(
                            state.copy(
                                connected = true,
                                mood = mood,
                                config = newCfg,
                            )
                        )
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
                        if (ip.isNotBlank() && (!state.connected || ip != manualHost || port != manualPort)) {
                            if (!state.connected) {
                                connectTo(ip, port)
                            }
                        }
                    } catch (_: Exception) {
                        // Socket timeout or non-JSON packet — loop again
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                try {
                    if (multicastLock?.isHeld == true) multicastLock.release()
                } catch (_: Exception) {
                }
            }
        }, "rear-eyes-udp-discovery").apply {
            isDaemon = true
            start()
        }
    }
}
