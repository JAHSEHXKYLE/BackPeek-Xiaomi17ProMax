package com.xiaomieyes.rear

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import rikka.shizuku.Shizuku

/**
 * Clean minimalist companion home screen on main display:
 *  - Live embedded preview of the cute white eyes
 *  - Detected rear display hardware status (e.g. Display 1, 976x596, lit/dim/off)
 *  - Same-Wi-Fi LAN connection status (UDP auto-discovery + manual IP fallback)
 *  - 1-tap no-root Rear Screen launch + Wake Rear Screen + Restore Xiaomi Rear Screen
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val SHIZUKU_REQ_CODE = 1001
        private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    }

    private lateinit var previewEyes: RearEyesView
    private lateinit var tvConnStatus: TextView
    private lateinit var tvMoodStatus: TextView
    private lateinit var tvShizukuStatus: TextView
    private lateinit var tvLaunchHint: TextView
    private lateinit var etHost: EditText
    private lateinit var etPort: EditText
    private lateinit var btnShizukuAction: Button

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refreshShizukuStatus() }
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { reqCode, grantResult ->
        if (reqCode == SHIZUKU_REQ_CODE) {
            refreshShizukuStatus()
            val ok = grantResult == PackageManager.PERMISSION_GRANTED
            Toast.makeText(
                this,
                if (ok) "Shizuku 授权成功，现在可直接点“投送到背屏”！" else "未授予 Shizuku 权限",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val connListener: (ConnectionState) -> Unit = { st ->
        previewEyes.setMood(st.mood)
        previewEyes.setEyeConfig(st.config)
        tvConnStatus.text = st.statusText
        tvConnStatus.setTextColor(if (st.connected) Color.parseColor("#34D399") else Color.parseColor("#94A3B8"))
        val moodZh = when (st.mood) {
            EyeMood.IDLE -> "常态（两只白色眼睛）"
            EyeMood.WORKING -> "工作中（忙碌动效）"
            EyeMood.COMPLETED -> "任务完成（开心笑眼）"
        }
        val rearRunningTag = if (RearEyesActivity.isRunningOnRear) " · 背屏运行中" else ""
        tvMoodStatus.text = "当前情绪：$moodZh$rearRunningTag"
        if (st.serverHost.isNotBlank() && !etHost.hasFocus() && etHost.text.isBlank()) {
            etHost.setText(st.serverHost)
            etPort.setText(st.serverPort.toString())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LanClient.ensureStarted(this)
        setContentView(buildUi())

        try {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Exception) {
        }
    }

    override fun onStart() {
        super.onStart()
        LanClient.addListener(connListener)
        refreshShizukuStatus()
    }

    override fun onStop() {
        LanClient.removeListener(connListener)
        super.onStop()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun isShizukuInstalled(): Boolean = try {
        packageManager.getPackageInfo(SHIZUKU_PKG, 0)
        true
    } catch (_: Exception) {
        false
    }

    private fun refreshShizukuStatus() {
        val meta = RearDisplayLauncher.getRearDisplayMeta(this)
        val displayNote = if (meta != null) {
            "背屏 Display ${meta.displayId} (${meta.width}×${meta.height}, ${meta.stateLabel()})"
        } else {
            "未检测到独立副屏(默认 ID=1)"
        }

        val running = RearDisplayLauncher.isShizukuRunning()
        val granted = RearDisplayLauncher.isShizukuReady()
        val installed = isShizukuInstalled()

        when {
            granted -> {
                tvShizukuStatus.text = "免 Root 背屏通道：Shizuku 已授权就绪\n硬件检测：$displayNote"
                tvShizukuStatus.setTextColor(Color.parseColor("#34D399"))
                btnShizukuAction.visibility = View.GONE
            }
            running -> {
                tvShizukuStatus.text = "免 Root 背屏通道：Shizuku 运行中，点击下方授权即可一键点亮背屏\n硬件检测：$displayNote"
                tvShizukuStatus.setTextColor(Color.parseColor("#FBBF24"))
                btnShizukuAction.text = "立即授权 Shizuku"
                btnShizukuAction.visibility = View.VISIBLE
                btnShizukuAction.setOnClickListener {
                    try {
                        Shizuku.requestPermission(SHIZUKU_REQ_CODE)
                    } catch (e: Exception) {
                        Toast.makeText(this, "请求 Shizuku 授权失败: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            installed -> {
                tvShizukuStatus.text = "免 Root 背屏通道：已安装 Shizuku 但尚未启动（请先打开 Shizuku 通过“无线调试”启动）\n硬件检测：$displayNote"
                tvShizukuStatus.setTextColor(Color.parseColor("#FBBF24"))
                btnShizukuAction.text = "打开 Shizuku 无线激活"
                btnShizukuAction.visibility = View.VISIBLE
                btnShizukuAction.setOnClickListener {
                    packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)?.let { startActivity(it) }
                }
            }
            else -> {
                tvShizukuStatus.text = "免 Root 背屏通道：未安装 Shizuku（小米澎湃 OS 3 需要 Shizuku 无线调试权限才能把任意 App 稳定投到背屏并防被原厂背屏覆盖）\n硬件检测：$displayNote"
                tvShizukuStatus.setTextColor(Color.parseColor("#FBBF24"))
                btnShizukuAction.text = "下载安装 Shizuku（免 Root 必需）"
                btnShizukuAction.visibility = View.VISIBLE
                btnShizukuAction.setOnClickListener {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/zh-hans/download/")))
                }
            }
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun cardBg(fillHex: String = "#13161E", strokeHex: String = "#232836", radiusDp: Int = 16): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun styledButton(label: String, primary: Boolean = false, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply {
                setColor(if (primary) Color.WHITE else Color.parseColor("#1D2230"))
                if (!primary) setStroke(dp(1), Color.parseColor("#2E3548"))
                cornerRadius = dp(12).toFloat()
            }
            setPadding(dp(14), dp(11), dp(14), dp(11))
            setOnClickListener { onClick() }
        }
    }

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0B0F"))
            setPadding(dp(18), dp(28), dp(18), dp(28))
        }

        root.addView(TextView(this).apply {
            text = "小米 17 Pro Max 背屏小眼睛"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        })
        root.addView(TextView(this).apply {
            text = "免 Root · 同 Wi-Fi 内网同步 Antigravity / Codex 状态"
            setTextColor(Color.parseColor("#8B93A7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(16))
        })

        // 1) Embedded OLED Eyes Preview Card
        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#000000", "#2A3042", 22)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        previewEyes = RearEyesView(this)
        previewCard.addView(previewEyes, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(175)
        ))
        root.addView(previewCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        tvMoodStatus = TextView(this).apply {
            text = "当前情绪：常态（两只白色眼睛）"
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(12))
        }
        root.addView(tvMoodStatus)

        // 2) Primary Rear Screen Controls
        val btnSendRear = styledButton("投送到背屏 (Display 1)", primary = true) {
            tvLaunchHint.text = "正在投送到背屏并点亮..."
            RearDisplayLauncher.launchOnRearScreen(this) { _, msg ->
                tvLaunchHint.text = msg
                refreshShizukuStatus()
            }
        }
        root.addView(btnSendRear, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val rearActionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rearActionRow.addView(
            styledButton("点亮背屏") {
                RearDisplayLauncher.wakeRearDisplayAsync(this) { _, msg ->
                    tvLaunchHint.text = msg
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        )
        rearActionRow.addView(
            styledButton("恢复小米原背屏") {
                RearDisplayLauncher.restoreXiaomiRearAsync(this) { _, msg ->
                    tvLaunchHint.text = msg
                    refreshShizukuStatus()
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(rearActionRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val btnOpenFull = styledButton("主屏全屏预览（三击退出 / 可配合 MRSS 切背屏）", primary = false) {
            val intent = Intent(this, RearEyesActivity::class.java).apply {
                putExtra(RearEyesActivity.EXTRA_WANT_REAR, false)
                putExtra(RearEyesActivity.EXTRA_ALLOW_MAIN_PREVIEW, true)
            }
            startActivity(intent)
        }
        root.addView(btnOpenFull, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        tvLaunchHint = TextView(this).apply {
            text = "提示：投到背屏后请翻转手机查看（三击背屏可退出并恢复原背屏）。"
            setTextColor(Color.parseColor("#8B93A7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(4), 0, dp(4), dp(14))
        }
        root.addView(tvLaunchHint)

        // 3) Shizuku No-Root Card (placed prominently so setup is crystal clear)
        val shizukuCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        tvShizukuStatus = TextView(this).apply {
            text = "正在检查免 Root 背屏通道..."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setLineSpacing(dp(3).toFloat(), 1.0f)
        }
        shizukuCard.addView(tvShizukuStatus)

        btnShizukuAction = styledButton("授权 Shizuku", primary = false) {}
        shizukuCard.addView(btnShizukuAction, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        root.addView(shizukuCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // 4) Wi-Fi LAN Connection Card
        val wifiCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        wifiCard.addView(TextView(this).apply {
            text = "同 Wi-Fi 内网连接"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        })
        tvConnStatus = TextView(this).apply {
            text = "正在局域网搜索电脑..."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, dp(10))
        }
        wifiCard.addView(tvConnStatus)

        val inputRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        etHost = EditText(this).apply {
            hint = "电脑局域网 IP (如 192.168.10.64)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = cardBg("#0B0D12", "#262C3D", 10)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            setSingleLine(true)
            setText(LanClient.getState().serverHost)
        }
        etPort = EditText(this).apply {
            hint = "端口"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            inputType = InputType.TYPE_CLASS_NUMBER
            background = cardBg("#0B0D12", "#262C3D", 10)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            setSingleLine(true)
            setText(LanClient.getState().serverPort.toString())
        }
        inputRow.addView(etHost, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.8f).apply {
            marginEnd = dp(8)
        })
        inputRow.addView(etPort, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f))
        wifiCard.addView(inputRow)

        val btnConnect = styledButton("手动连接 / 保存地址", primary = false) {
            val host = etHost.text.toString().trim()
            val port = etPort.text.toString().trim().toIntOrNull() ?: 18765
            if (host.isEmpty()) {
                Toast.makeText(this, "请先输入电脑局域网 IP", Toast.LENGTH_SHORT).show()
            } else {
                LanClient.connectTo(host, port)
            }
        }
        wifiCard.addView(btnConnect, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        root.addView(wifiCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // 5) Local Quick Test Card
        val testCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        testCard.addView(TextView(this).apply {
            text = "本地预览测试表情"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, dp(10))
        })
        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        testRow.addView(styledButton("常态") { LanClient.setLocalPreviewMood(EyeMood.IDLE) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        testRow.addView(styledButton("忙碌") { LanClient.setLocalPreviewMood(EyeMood.WORKING) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        testRow.addView(styledButton("完成") { LanClient.setLocalPreviewMood(EyeMood.COMPLETED) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        testCard.addView(testRow)
        root.addView(testCard)

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0B0F"))
            addView(root)
        }
    }
}
