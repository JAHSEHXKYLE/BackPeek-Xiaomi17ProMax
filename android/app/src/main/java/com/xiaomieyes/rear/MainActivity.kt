package com.xiaomieyes.rear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku

/**
 * Companion home screen on main display:
 *  - Live embedded preview of the cute white eyes + active agent logo
 *  - Human-in-the-loop Agent Interaction & Remote Reply card (Antigravity / Codex)
 *  - 1-tap no-root Rear Screen launch + Wake + Restore Xiaomi Rear Screen
 *  - Always-On Guard, Rear Proximity Cover Auto-Sleep, Xiaomi Super Island, Linear Motor Haptics
 *  - Same-Wi-Fi LAN connection status (UDP auto-discovery + manual IP fallback)
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val SHIZUKU_REQ_CODE = 1001
        private const val NOTIF_REQ_CODE = 1002
        private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    }

    private lateinit var previewEyes: RearEyesView
    private lateinit var tvConnStatus: TextView
    private lateinit var tvMoodStatus: TextView
    private lateinit var tvGuardStatus: TextView
    private lateinit var tvIslandStatus: TextView
    private lateinit var tvShizukuStatus: TextView
    private lateinit var tvLaunchHint: TextView
    private lateinit var etHost: EditText
    private lateinit var etPort: EditText
    private lateinit var btnShizukuAction: Button
    private lateinit var btnIslandSettings: Button
    private lateinit var swAlwaysOn: SwitchCompat
    private lateinit var swCoverProtect: SwitchCompat
    private lateinit var swSuperIsland: SwitchCompat
    private lateinit var swHaptics: SwitchCompat

    // Human-in-the-loop interaction & reply views
    private lateinit var interactionCard: LinearLayout
    private lateinit var queueBar: LinearLayout
    private lateinit var tvQueueIndicator: TextView
    private lateinit var btnQueuePrev: Button
    private lateinit var btnQueueNext: Button
    private lateinit var tvInteractionTitle: TextView
    private lateinit var tvInteractionMeta: TextView
    private lateinit var tvInteractionRetryHint: TextView
    private lateinit var tvInteractionBody: TextView
    private lateinit var optionsContainer: LinearLayout
    private lateinit var optionsScroll: HorizontalScrollView
    private lateinit var etReplyInput: EditText
    private lateinit var tvReplyFeedback: TextView
    private lateinit var btnTargetAgy: Button
    private lateinit var btnTargetCodex: Button
    private lateinit var btnSendReply: Button
    private lateinit var btnPressEnterCard: Button
    private lateinit var btnOpenPopupDialog: Button
    private lateinit var btnDismissInteraction: Button

    private var selectedReplyTarget: String = "antigravity"
    private var selectedQueueInteractionId: String? = null
    private var cardSelectedOptionIndex: Int? = null
    private var renderedInteractionSig: String? = null
    private var interactionDialog: AlertDialog? = null
    private var activeDialogInteractionId: String? = null
    private var activeDialogSignature: String? = null
    private var dialogSendBtn: Button? = null
    private var dialogStatusTv: TextView? = null
    private var dialogPressEnterBtn: Button? = null
    private var dialogInputRef: EditText? = null
    private var dialogSendingInFlight: Boolean = false
    private val snoozedDialogInteractionIds = HashSet<String>()
    private var forceOpenPopupPending: Boolean = false
    private var isActivityResumed: Boolean = false

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refreshStatusCards() }
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { reqCode, grantResult ->
        if (reqCode == SHIZUKU_REQ_CODE) {
            refreshStatusCards()
            val ok = grantResult == PackageManager.PERMISSION_GRANTED
            Toast.makeText(
                this,
                if (ok) "Shizuku 授权成功，现在可一键投送背屏并开启息屏独立常亮！" else "未授予 Shizuku 权限",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val replyAckListener: (ReplyAck) -> Unit = { ack ->
        val colorHex = when {
            ack.alreadyResolved || (ack.delivered && ack.verified) -> "#34D399"
            ack.delivered && ack.verifying -> "#60A5FA"
            ack.needsRetry || !ack.ok -> "#FBBF24"
            else -> "#34D399"
        }
        val prefix = when {
            ack.alreadyResolved || (ack.delivered && ack.verified) -> ""
            ack.delivered && ack.verifying -> "⏳ "
            ack.needsRetry || !ack.ok -> "⚠ "
            else -> "✓ "
        }
        tvReplyFeedback.text = "$prefix${ack.message}"
        tvReplyFeedback.setTextColor(Color.parseColor(colorHex))
        tvReplyFeedback.visibility = View.VISIBLE

        val matchesDialog = activeDialogInteractionId != null &&
            (ack.interactionId == null || ack.interactionId == activeDialogInteractionId)
        if (matchesDialog && interactionDialog?.isShowing == true) {
            dialogSendingInFlight = false
            if (ack.alreadyResolved || (ack.delivered && !ack.needsRetry)) {
                dismissInteractionDialog(snooze = false)
                // If another agent still has a queued question waiting, show it next automatically
                val nextWaiting = LanClient.getState().pendingInteractions
                    .firstOrNull { it.id != ack.interactionId && it.id !in snoozedDialogInteractionIds }
                if (isActivityResumed && nextWaiting != null) {
                    selectedQueueInteractionId = nextWaiting.id
                    showInteractionPopupDialog(nextWaiting, LanClient.getState().pendingInteractions)
                }
            } else {
                dialogSendBtn?.isEnabled = true
                dialogSendBtn?.text = "重新确认并发送"
                dialogStatusTv?.apply {
                    text = "⚠ ${ack.message}"
                    setTextColor(Color.parseColor("#FBBF24"))
                    visibility = View.VISIBLE
                }
                dialogPressEnterBtn?.visibility = View.VISIBLE
            }
        }
        Toast.makeText(this, ack.message, if (ack.needsRetry) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    private val connListener: (ConnectionState) -> Unit = { st ->
        previewEyes.setMood(st.mood)
        previewEyes.setActiveSources(st.displaySources)
        previewEyes.setEyeConfig(st.config)
        tvConnStatus.text = st.statusText
        tvConnStatus.setTextColor(if (st.connected) Color.parseColor("#34D399") else Color.parseColor("#94A3B8"))
        val qSuffix = if (st.pendingInteractions.size > 1) "（共 ${st.pendingInteractions.size} 条待回复）" else ""
        val moodZh = when (st.mood) {
            EyeMood.IDLE -> "常态（两只白色眼睛）"
            EyeMood.WORKING -> "工作中（忙碌动效）"
            EyeMood.COMPLETED -> "任务完成（开心笑眼）"
            EyeMood.NEEDS_ACTION -> "疑问等待中$qSuffix"
        }
        val srcTag = if (st.displaySources.isNotEmpty()) {
            val agy = st.displaySources.count { it == "antigravity" }
            val cdx = st.displaySources.count { it == "codex" }
            val parts = buildList {
                if (agy > 0) add(if (agy > 1) "Antigravity×$agy" else "Antigravity")
                if (cdx > 0) add(if (cdx > 1) "Codex×$cdx" else "Codex")
            }
            if (parts.isNotEmpty()) " [" + parts.joinToString(" + ") + "]" else ""
        } else ""
        val rearRunningTag = if (RearEyesActivity.isRunningOnRear) " · 背屏运行中" else ""
        tvMoodStatus.text = "当前情绪：$moodZh$srcTag$rearRunningTag"
        if (st.serverHost.isNotBlank() && !etHost.hasFocus() && etHost.text.isBlank()) {
            etHost.setText(st.serverHost)
            etPort.setText(st.serverPort.toString())
        }
        renderInteractionQueue(st.pendingInteractions)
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

        requestNotificationPermissionIfNeeded()
        handleIntentExtras(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntentExtras(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        val openPopup = intent?.getBooleanExtra("open_reply_popup", false) == true
        val focusReply = intent?.getBooleanExtra("focus_reply", false) == true
        if (openPopup || focusReply) {
            snoozedDialogInteractionIds.clear()
            forceOpenPopupPending = true
            val list = LanClient.getState().pendingInteractions
            val target = resolveSelectedInteraction(list)
            if (target != null && isActivityResumed) {
                forceOpenPopupPending = false
                showInteractionPopupDialog(target, list)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    NOTIF_REQ_CODE
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        LanClient.addListener(connListener)
        LanClient.addReplyAckListener(replyAckListener)
        refreshStatusCards()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        val list = LanClient.getState().pendingInteractions
        val target = resolveSelectedInteraction(list)
        if (target != null &&
            (forceOpenPopupPending || (target.id != activeDialogInteractionId && target.id !in snoozedDialogInteractionIds))
        ) {
            forceOpenPopupPending = false
            showInteractionPopupDialog(target, list)
        }
    }

    override fun onPause() {
        isActivityResumed = false
        super.onPause()
    }

    override fun onStop() {
        LanClient.removeListener(connListener)
        LanClient.removeReplyAckListener(replyAckListener)
        super.onStop()
    }

    override fun onDestroy() {
        dismissInteractionDialog(snooze = false)
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun resolveSelectedInteraction(list: List<PendingInteraction>): PendingInteraction? {
        if (list.isEmpty()) {
            selectedQueueInteractionId = null
            return null
        }
        val matched = selectedQueueInteractionId?.let { id -> list.firstOrNull { it.id == id } }
        val chosen = matched ?: list.first()
        selectedQueueInteractionId = chosen.id
        return chosen
    }

    private fun cycleQueueSelection(delta: Int, reopenDialog: Boolean) {
        val list = LanClient.getState().pendingInteractions
        if (list.size <= 1) return
        val curIdx = list.indexOfFirst { it.id == selectedQueueInteractionId }.coerceAtLeast(0)
        val nextIdx = (curIdx + delta + list.size) % list.size
        val nextItem = list[nextIdx]
        selectedQueueInteractionId = nextItem.id
        cardSelectedOptionIndex = null
        snoozedDialogInteractionIds.remove(nextItem.id)
        renderInteractionQueue(list)
        if (reopenDialog && isActivityResumed) {
            showInteractionPopupDialog(nextItem, list)
        }
    }

    private fun formatAgentBadge(interaction: PendingInteraction): String {
        val base = when (interaction.source.lowercase()) {
            "codex" -> "Codex"
            "antigravity" -> "Antigravity"
            else -> interaction.source.ifBlank { "AI" }
        }
        return if (interaction.sessionLabel.isNotBlank()) "$base · ${interaction.sessionLabel}" else base
    }

    private fun formatKindLabel(interaction: PendingInteraction): String = when {
        interaction.commandApproval -> "电脑端授权弹窗"
        interaction.kind == "approval" -> "计划审阅确认"
        interaction.interactiveModal -> "交互选择弹窗"
        else -> "对话提问"
    }

    private fun dismissInteractionDialog(snooze: Boolean) {
        if (snooze && activeDialogInteractionId != null) {
            snoozedDialogInteractionIds.add(activeDialogInteractionId!!)
        }
        try {
            interactionDialog?.dismiss()
        } catch (_: Exception) {
        }
        interactionDialog = null
        activeDialogInteractionId = null
        activeDialogSignature = null
        dialogSendBtn = null
        dialogStatusTv = null
        dialogPressEnterBtn = null
        dialogInputRef = null
        dialogSendingInFlight = false
    }

    /**
     * Full-content, multi-agent modal reply dialog with explicit selection & confirm-and-send,
     * keeping the dialog open for 1-tap retry if desktop delivery fails or awaits Enter.
     * Automatically closes the moment the user replies manually on PC!
     */
    private fun showInteractionPopupDialog(
        interaction: PendingInteraction,
        queue: List<PendingInteraction> = LanClient.getState().pendingInteractions,
    ) {
        if (isFinishing || isDestroyed) return
        val qIdx = queue.indexOfFirst { it.id == interaction.id }.coerceAtLeast(0)
        val qTotal = queue.size.coerceAtLeast(1)
        val sig = "${interaction.id}|${interaction.content.length}|${interaction.retryHint}|$qIdx/$qTotal"
        if (interactionDialog?.isShowing == true && activeDialogSignature == sig) return

        dismissInteractionDialog(snooze = false)
        activeDialogInteractionId = interaction.id
        activeDialogSignature = sig
        selectedQueueInteractionId = interaction.id
        selectedReplyTarget = if (interaction.source == "codex") "codex" else "antigravity"
        updateReplyTargetButtons()

        val srcLabel = if (interaction.source == "codex") "Codex" else "Antigravity"
        val badgeLabel = formatAgentBadge(interaction)
        val kindLabel = formatKindLabel(interaction)
        val logoRes = if (interaction.source == "codex") R.drawable.ic_logo_codex else R.drawable.ic_logo_antigravity

        val screenH = resources.displayMetrics.heightPixels
        val bodyHeightPx = (screenH * 0.34f).toInt().coerceIn(dp(200), dp(360))

        val outerScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            background = ColorDrawable(Color.TRANSPARENT)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#12151F", "#FBBF24", 22)
            setPadding(dp(16), dp(16), dp(16), dp(14))
        }
        outerScroll.addView(container, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Multi-agent queue switcher bar (shown when 2+ agents/sessions ask concurrently)
        if (qTotal > 1) {
            val pagerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardBg("#1C1A12", "#926B1F", 10)
                setPadding(dp(8), dp(5), dp(8), dp(5))
            }
            val btnPrev = styledButton("< 上一条", primary = false) {
                cycleQueueSelection(-1, reopenDialog = true)
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                minHeight = 0
                minimumHeight = 0
            }
            val tvPager = TextView(this).apply {
                text = "待回复队列 ${qIdx + 1} / $qTotal"
                setTextColor(Color.parseColor("#FDE68A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
            }
            val btnNext = styledButton("下一条 >", primary = false) {
                cycleQueueSelection(1, reopenDialog = true)
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                minHeight = 0
                minimumHeight = 0
            }
            pagerRow.addView(btnPrev, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            pagerRow.addView(tvPager, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            pagerRow.addView(btnNext, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            container.addView(pagerRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
        }

        // Header: Agent Brand Badge + Amber Title + Kind + Timestamp
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logoWrap = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#0A0C12"))
                setStroke(dp(1), Color.parseColor("#FBBF24"))
            }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(logoRes)
                setColorFilter(Color.WHITE)
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
        }
        headerRow.addView(logoWrap, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })

        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "$badgeLabel 等待回复"
            setTextColor(Color.parseColor("#FBBF24"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            paint.isFakeBoldText = true
        })
        titleCol.addView(TextView(this).apply {
            val timePart = if (interaction.time.isNotBlank()) "${interaction.time} · " else ""
            val lenPart = if (interaction.content.length > 200) " · 全文 ${interaction.content.length} 字（可上下滑动）" else ""
            text = "$timePart$kindLabel$lenPart"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        })
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(headerRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Retry / Unverified Warning Banner (if present)
        val statusTv = TextView(this).apply {
            background = cardBg("#261B0D", "#F59E0B", 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setLineSpacing(dp(2).toFloat(), 1.0f)
            if (interaction.retryHint.isNotBlank()) {
                text = "⚠ ${interaction.retryHint}"
                visibility = View.VISIBLE
            } else {
                visibility = View.GONE
            }
        }
        dialogStatusTv = statusTv
        container.addView(statusTv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        // Full, Untruncated, Selectable, Smooth-Scrolling Question Body
        val fullBodyText = buildString {
            if (interaction.title.isNotBlank() && !interaction.content.startsWith(interaction.title)) {
                append(interaction.title)
                append("\n\n")
            }
            append(interaction.content.ifBlank { "智能体正在等待你的确认或反馈。" })
        }
        val bodyScroll = ScrollView(this).apply {
            background = cardBg("#0A0C12", "#262D40", 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isVerticalScrollBarEnabled = true
            setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                } else if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
            addView(TextView(this@MainActivity).apply {
                text = fullBodyText
                setTextColor(Color.parseColor("#F8FAFC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(3).toFloat(), 1.0f)
                setTextIsSelectable(true)
            })
        }
        val bodyLpHeight = if (fullBodyText.length < 180) ViewGroup.LayoutParams.WRAP_CONTENT else bodyHeightPx
        container.addView(bodyScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, bodyLpHeight
        ).apply { bottomMargin = dp(10) })

        if (interaction.commandApproval) {
            // Elevated OS sandbox-bypass approval: strictly manual confirm on PC (never auto-bypass!)
            container.addView(TextView(this).apply {
                text = "🔒 该操作涉及电脑端沙盒外命令授权，请在电脑弹窗直接点击「允许」或「拒绝」。操作完成后，手机背屏疑问表情与本弹窗会自动消失。"
                setTextColor(Color.parseColor("#FDE68A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setLineSpacing(dp(3).toFloat(), 1.0f)
                background = cardBg("#1E1A11", "#926B1F", 10)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
        } else {
            var chosenOptionIdx: Int? = null
            var chosenOptionText: String? = null
            val optButtons = mutableListOf<Button>()
            lateinit var btnDialogSend: Button
            lateinit var dialogInput: EditText

            fun refreshOptionStyles() {
                optButtons.forEachIndexed { idx, btn ->
                    val active = (chosenOptionIdx == idx)
                    btn.setTextColor(if (active) Color.parseColor("#0B0D12") else Color.parseColor("#FEF3C7"))
                    btn.paint.isFakeBoldText = active
                    btn.background = GradientDrawable().apply {
                        setColor(if (active) Color.parseColor("#FBBF24") else Color.parseColor("#1D1B14"))
                        setStroke(dp(if (active) 2 else 1), Color.parseColor(if (active) "#FDE68A" else "#926B1F"))
                        cornerRadius = dp(11).toFloat()
                    }
                }
                if (!dialogSendingInFlight) {
                    val customTxt = dialogInput.text.toString().trim()
                    btnDialogSend.text = when {
                        customTxt.isNotEmpty() -> "确认并发送自定义回复给 $srcLabel"
                        chosenOptionIdx != null -> "确认并发送第 ${chosenOptionIdx!! + 1} 项给 $srcLabel"
                        else -> "确认并发送回复给 $srcLabel"
                    }
                }
            }

            if (interaction.options.isNotEmpty()) {
                container.addView(TextView(this).apply {
                    text = "点选下方选项后，点击底部「确认并发送」（防误触）："
                    setTextColor(Color.parseColor("#CBD5E1"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, 0, 0, dp(6))
                })
                val optsCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                interaction.options.forEachIndexed { idx, opt ->
                    val optBtn = Button(this).apply {
                        text = opt
                        isAllCaps = false
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setLineSpacing(dp(2).toFloat(), 1.0f)
                        setPadding(dp(12), dp(9), dp(12), dp(9))
                        setOnClickListener {
                            if (dialogSendingInFlight) return@setOnClickListener
                            chosenOptionIdx = idx
                            chosenOptionText = opt
                            if (dialogInput.text.isNotEmpty()) {
                                dialogInput.setText("")
                            }
                            refreshOptionStyles()
                        }
                    }
                    optButtons.add(optBtn)
                    optsCol.addView(optBtn, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) })
                }
                container.addView(optsCol, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) })
            }

            // Custom Freeform Reply Box
            dialogInput = EditText(this).apply {
                hint = "或输入自定义完整回复发给 $srcLabel..."
                setHintTextColor(Color.parseColor("#64748B"))
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                background = cardBg("#0A0C12", "#333B52", 11)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                minLines = 2
                maxLines = 5
                gravity = Gravity.TOP or Gravity.START
            }
            dialogInputRef = dialogInput
            container.addView(dialogInput, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })

            // Primary Confirm & Send Button (keeps dialog alive until PC confirms delivered!)
            btnDialogSend = styledButton("确认并发送回复给 $srcLabel", primary = true) {
                if (dialogSendingInFlight) return@styledButton
                val customTxt = dialogInput.text.toString().trim()
                val finalTxt = if (customTxt.isNotEmpty()) customTxt else chosenOptionText.orEmpty().trim()
                val optIdx = if (customTxt.isNotEmpty()) null else chosenOptionIdx
                if (finalTxt.isEmpty()) {
                    Toast.makeText(this, "请先点选上方选项或输入回复内容", Toast.LENGTH_SHORT).show()
                    return@styledButton
                }
                if (interaction.id.startsWith("local-")) {
                    dismissInteractionDialog(snooze = false)
                    sendUserReply(finalTxt, interaction.id, optIdx, sourceOverride = interaction.source)
                    return@styledButton
                }
                dialogSendingInFlight = true
                btnDialogSend.isEnabled = false
                btnDialogSend.text = "正在精准投递并提交到 $srcLabel…"
                statusTv.apply {
                    text = "⏳ 正在将回复发送到电脑端 $badgeLabel 窗口并提交…"
                    setTextColor(Color.parseColor("#93C5FD"))
                    visibility = View.VISIBLE
                }
                sendUserReply(finalTxt, interaction.id, optIdx, sourceOverride = interaction.source)
            }
            dialogSendBtn = btnDialogSend
            container.addView(btnDialogSend, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })

            // Dedicated "补按回车提交" helper (shown whenever a prior delivery needs retry/unverified)
            val btnEnterOnly = styledButton("仅补按回车 / 点击提交（防重复粘贴）", primary = false) {
                if (dialogSendingInFlight) return@styledButton
                dialogSendingInFlight = true
                btnDialogSend.isEnabled = false
                statusTv.apply {
                    text = "⏳ 正在向 $srcLabel 窗口补发提交 / 回车…"
                    setTextColor(Color.parseColor("#93C5FD"))
                    visibility = View.VISIBLE
                }
                LanClient.sendReply(
                    source = interaction.source,
                    text = "",
                    interactionId = interaction.id,
                    autoSubmit = true,
                    pressEnterOnly = true,
                )
            }.apply {
                visibility = if (interaction.retryHint.isNotBlank()) View.VISIBLE else View.GONE
            }
            dialogPressEnterBtn = btnEnterOnly
            container.addView(btnEnterOnly, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })

            dialogInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (!s.isNullOrBlank() && chosenOptionIdx != null) {
                        chosenOptionIdx = null
                        chosenOptionText = null
                    }
                    refreshOptionStyles()
                }
            })
            refreshOptionStyles()
        }

        // Bottom Secondary Row: Snooze ("稍后") & Dismiss ("忽略")
        val bottomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnLater = styledButton("收起到主页", primary = false) {
            dismissInteractionDialog(snooze = true)
        }
        val btnIgnore = styledButton("忽略此条", primary = false) {
            dismissInteractionDialog(snooze = false)
            LanClient.dismissInteraction(interaction.id)
        }
        bottomRow.addView(btnLater, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        bottomRow.addView(btnIgnore, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(bottomRow)

        val dlg = AlertDialog.Builder(this)
            .setView(outerScroll)
            .setCancelable(true)
            .create()
        dlg.setOnCancelListener {
            snoozedDialogInteractionIds.add(interaction.id)
            interactionDialog = null
            activeDialogInteractionId = null
            activeDialogSignature = null
            dialogSendBtn = null
            dialogStatusTv = null
            dialogPressEnterBtn = null
            dialogSendingInFlight = false
        }
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        interactionDialog = dlg
        dlg.show()
    }

    private fun renderInteractionQueue(list: List<PendingInteraction>) {
        // Prune snoozed IDs that have already been resolved (e.g. answered on PC!)
        val activeIds = list.map { it.id }.toSet()
        snoozedDialogInteractionIds.retainAll(activeIds)

        // CRITICAL: If the currently open popup dialog's interaction was resolved on PC, close it IMMEDIATELY!
        if (activeDialogInteractionId != null && activeDialogInteractionId !in activeIds) {
            dismissInteractionDialog(snooze = false)
        }

        val interaction = resolveSelectedInteraction(list)
        if (interaction == null) {
            renderedInteractionSig = null
            cardSelectedOptionIndex = null
            queueBar.visibility = View.GONE
            tvInteractionMeta.visibility = View.GONE
            tvInteractionRetryHint.visibility = View.GONE
            btnPressEnterCard.visibility = View.GONE
            interactionCard.background = cardBg("#13161E", "#232836", 16)
            tvInteractionTitle.text = "远程回复智能体（当前无待处理请求）"
            tvInteractionTitle.setTextColor(Color.WHITE)
            tvInteractionBody.text = "当 Antigravity 或 Codex（含多会话 / 子智能体）提出问题、请求确认或给出选项时，背屏会显示疑问表情，手机端会自动弹出完整回复窗口；电脑端手动回复后会自动清除。"
            tvInteractionBody.setTextColor(Color.parseColor("#8B93A7"))
            optionsScroll.visibility = View.GONE
            btnOpenPopupDialog.visibility = View.GONE
            btnDismissInteraction.visibility = View.GONE
            btnSendReply.isEnabled = true
            btnSendReply.text = "发送消息给智能体"
            updateReplyTargetButtons()
            return
        }

        val curIdx = list.indexOfFirst { it.id == interaction.id }.coerceAtLeast(0)
        if (list.size > 1) {
            queueBar.visibility = View.VISIBLE
            tvQueueIndicator.text = "多智能体待回复：${curIdx + 1} / ${list.size}"
        } else {
            queueBar.visibility = View.GONE
        }

        // Highlight pending human action with FULL untruncated text!
        interactionCard.background = cardBg("#1A1710", "#FBBF24", 16)
        val badgeLabel = formatAgentBadge(interaction)
        val timeSuffix = if (interaction.time.isNotBlank()) " · ${interaction.time}" else ""
        tvInteractionTitle.text = "疑问待回复：$badgeLabel$timeSuffix"
        tvInteractionTitle.setTextColor(Color.parseColor("#FBBF24"))

        val lenNote = if (interaction.content.length > 200) " · 全文 ${interaction.content.length} 字" else ""
        tvInteractionMeta.text = "${formatKindLabel(interaction)}$lenNote · 电脑端手动回复后将自动消除"
        tvInteractionMeta.visibility = View.VISIBLE

        if (interaction.retryHint.isNotBlank()) {
            tvInteractionRetryHint.text = "⚠ ${interaction.retryHint}"
            tvInteractionRetryHint.visibility = View.VISIBLE
            btnPressEnterCard.visibility = if (interaction.commandApproval) View.GONE else View.VISIBLE
        } else {
            tvInteractionRetryHint.visibility = View.GONE
            btnPressEnterCard.visibility = View.GONE
        }

        tvInteractionBody.text = buildString {
            if (interaction.title.isNotBlank() && !interaction.content.startsWith(interaction.title)) {
                append(interaction.title)
                append("\n\n")
            }
            append(interaction.content)
        }
        tvInteractionBody.setTextColor(Color.parseColor("#F8FAFC"))
        btnOpenPopupDialog.visibility = View.VISIBLE
        btnDismissInteraction.visibility = View.VISIBLE
        btnSendReply.isEnabled = !interaction.commandApproval
        btnSendReply.text = if (interaction.commandApproval) "请在电脑端手动授权" else "确认并发送回复"

        val sig = "${interaction.id}|${interaction.options.size}|${interaction.retryHint}|$curIdx/${list.size}"
        if (renderedInteractionSig != sig) {
            val isNewId = renderedInteractionSig?.substringBefore('|') != interaction.id
            renderedInteractionSig = sig
            if (isNewId) {
                cardSelectedOptionIndex = null
                selectedReplyTarget = if (interaction.source == "codex") "codex" else "antigravity"
                updateReplyTargetButtons()
            }

            optionsContainer.removeAllViews()
            if (interaction.options.isNotEmpty() && !interaction.commandApproval) {
                optionsScroll.visibility = View.VISIBLE
                interaction.options.forEachIndexed { idx, opt ->
                    val chip = styledButton(opt, primary = (cardSelectedOptionIndex == idx)) {
                        cardSelectedOptionIndex = idx
                        etReplyInput.setText(opt)
                        etReplyInput.setSelection(opt.length)
                        Toast.makeText(this, "已选中第 ${idx + 1} 项，点「确认并发送回复」立即提交", Toast.LENGTH_SHORT).show()
                        renderedInteractionSig = null
                        renderInteractionQueue(LanClient.getState().pendingInteractions)
                    }.apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setPadding(dp(12), dp(7), dp(12), dp(7))
                    }
                    optionsContainer.addView(
                        chip,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = dp(8) }
                    )
                }
            } else {
                optionsScroll.visibility = View.GONE
            }
        }

        // Auto-pop or refresh modal reply dialog when a new question (or retryHint) arrives in foreground!
        if (isActivityResumed) {
            val dialogTarget = if (activeDialogInteractionId != null && activeDialogInteractionId in activeIds) {
                list.firstOrNull { it.id == activeDialogInteractionId } ?: interaction
            } else {
                list.firstOrNull { it.id !in snoozedDialogInteractionIds } ?: interaction
            }
            val needOpen = forceOpenPopupPending ||
                (dialogTarget.id != activeDialogInteractionId && dialogTarget.id !in snoozedDialogInteractionIds)
            val hasDraft = dialogInputRef?.text?.isNotBlank() == true
            val needUpdateRetry = interactionDialog?.isShowing == true &&
                activeDialogInteractionId == dialogTarget.id &&
                !dialogSendingInFlight &&
                !hasDraft &&
                activeDialogSignature != "${dialogTarget.id}|${dialogTarget.content.length}|${dialogTarget.retryHint}|${list.indexOfFirst { it.id == dialogTarget.id }.coerceAtLeast(0)}/${list.size}"
            if (needOpen || needUpdateRetry) {
                forceOpenPopupPending = false
                showInteractionPopupDialog(dialogTarget, list)
            }
        }
    }

    private fun updateReplyTargetButtons() {
        val agySelected = selectedReplyTarget == "antigravity"
        btnTargetAgy.setTextColor(if (agySelected) Color.BLACK else Color.WHITE)
        btnTargetAgy.background = GradientDrawable().apply {
            setColor(if (agySelected) Color.WHITE else Color.parseColor("#1D2230"))
            cornerRadius = dp(10).toFloat()
        }
        btnTargetCodex.setTextColor(if (!agySelected) Color.BLACK else Color.WHITE)
        btnTargetCodex.background = GradientDrawable().apply {
            setColor(if (!agySelected) Color.WHITE else Color.parseColor("#1D2230"))
            cornerRadius = dp(10).toFloat()
        }
    }

    private fun sendUserReply(
        text: String,
        interactionId: String? = selectedQueueInteractionId ?: LanClient.getState().pendingInteraction?.id,
        optionIndex: Int? = null,
        sourceOverride: String? = null,
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            Toast.makeText(this, "请先点选选项或输入要回复的内容", Toast.LENGTH_SHORT).show()
            return
        }
        val targetSource = sourceOverride?.takeIf { it.isNotBlank() } ?: selectedReplyTarget
        // Handle local offline preview test interactions gracefully
        if (interactionId != null && interactionId.startsWith("local-")) {
            LanClient.dismissInteraction(interactionId)
            tvReplyFeedback.text = "✓ 本地模拟已回复：$clean"
            tvReplyFeedback.setTextColor(Color.parseColor("#34D399"))
            tvReplyFeedback.visibility = View.VISIBLE
            Toast.makeText(this, "本地模拟已回复：$clean", Toast.LENGTH_SHORT).show()
            etReplyInput.setText("")
            cardSelectedOptionIndex = null
            return
        }
        tvReplyFeedback.text = "⏳ 正在投递并提交到电脑端 ${if (targetSource == "codex") "Codex" else "Antigravity"}…"
        tvReplyFeedback.setTextColor(Color.parseColor("#93C5FD"))
        tvReplyFeedback.visibility = View.VISIBLE
        LanClient.sendReply(
            source = targetSource,
            text = clean,
            interactionId = interactionId,
            autoSubmit = true,
            optionIndex = optionIndex,
        )
        if (interactionDialog?.isShowing != true) {
            etReplyInput.setText("")
            cardSelectedOptionIndex = null
        }
    }

    private fun isShizukuInstalled(): Boolean = try {
        packageManager.getPackageInfo(SHIZUKU_PKG, 0)
        true
    } catch (_: Exception) {
        false
    }

    private fun syncKeepAliveService() {
        val alwaysOn = RearSettings.isAlwaysOnEnabled(this)
        val coverProtect = RearSettings.isCoverProtectEnabled(this)
        if (alwaysOn || coverProtect) {
            if (RearEyesActivity.isRunningOnRear || RearKeepAliveService.isServiceRunning) {
                RearKeepAliveService.startOrRefresh(this)
            }
        } else {
            RearKeepAliveService.stopOnly(this)
        }
        refreshStatusCards()
    }

    private fun refreshStatusCards() {
        val meta = RearDisplayLauncher.getRearDisplayMeta(this)
        val displayNote = if (meta != null) {
            "背屏 Display ${meta.displayId} (${meta.width}×${meta.height}, ${meta.stateLabel()})"
        } else {
            "未检测到独立副屏(默认 ID=1)"
        }

        val rearSensor = BackProximityGuard.findRearProximitySensor(this)
        val sensorNote = rearSensor?.name ?: "未检测到背面接近传感器"

        val guardState = when {
            RearKeepAliveService.isServiceRunning && RearKeepAliveService.isBackCurrentlyCovered ->
                "守护状态：背面已遮挡 → 背屏暂停熄屏省电中"
            RearKeepAliveService.isServiceRunning && RearKeepAliveService.isRearWakeLockHeld ->
                "守护状态：Display 1 独立常亮锁已生效（主屏可放心熄屏）"
            RearKeepAliveService.isServiceRunning ->
                "守护状态：前台守护运行中（正在绑定背屏独立锁）"
            else ->
                "守护状态：未启动（点上方“投送到背屏”自动启用）"
        }
        tvGuardStatus.text = "$guardState\n背面传感器：$sensorNote"
        tvGuardStatus.setTextColor(
            if (RearKeepAliveService.isRearWakeLockHeld) Color.parseColor("#34D399")
            else Color.parseColor("#94A3B8")
        )

        val cap = SuperIslandController.checkCapability(this)
        val notifStr = if (cap.postNotificationsGranted) "通知权限已开" else "未开通知权限"
        val promoStr = if (cap.promotedLiveUpdatesAllowed) "实时更新胶囊已开" else "实时更新未开启"
        val focusStr = if (cap.xiaomiFocusAllowed) "小米焦点白名单已放行" else "小米官方焦点白名单未放行(自动走原生实时更新)"
        tvIslandStatus.text = "超级岛通道：$notifStr · $promoStr\n焦点协议 v${cap.focusProtocolVersion}：$focusStr"
        tvIslandStatus.setTextColor(
            if (cap.postNotificationsGranted && (cap.promotedLiveUpdatesAllowed || cap.xiaomiFocusAllowed)) {
                Color.parseColor("#34D399")
            } else {
                Color.parseColor("#FBBF24")
            }
        )
        btnIslandSettings.visibility =
            if (!cap.postNotificationsGranted || !cap.promotedLiveUpdatesAllowed) View.VISIBLE else View.GONE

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
                tvShizukuStatus.text = "免 Root 背屏通道：Shizuku 运行中，点击下方授权即可一键点亮与独立常亮\n硬件检测：$displayNote"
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
                tvShizukuStatus.text = "免 Root 背屏通道：已安装 Shizuku 但尚未启动（请打开 Shizuku 通过“无线调试”启动）\n硬件检测：$displayNote"
                tvShizukuStatus.setTextColor(Color.parseColor("#FBBF24"))
                btnShizukuAction.text = "打开 Shizuku 无线激活"
                btnShizukuAction.visibility = View.VISIBLE
                btnShizukuAction.setOnClickListener {
                    packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)?.let { startActivity(it) }
                }
            }
            else -> {
                tvShizukuStatus.text = "免 Root 背屏通道：未安装 Shizuku（小米澎湃 OS 3 需要 Shizuku 无线调试权限）\n硬件检测：$displayNote"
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

    private fun buildSwitchRow(
        title: String,
        subtitle: String,
        initialChecked: Boolean,
        onToggle: (Boolean) -> Unit,
    ): Pair<LinearLayout, SwitchCompat> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor("#8B93A7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(2), 0, 0)
        })
        val sw = SwitchCompat(this).apply {
            isChecked = initialChecked
            setOnCheckedChangeListener { _, checked -> onToggle(checked) }
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(10)
        })
        row.addView(sw)
        return row to sw
    }

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0B0F"))
            setPadding(dp(18), dp(28), dp(18), dp(28))
        }

        root.addView(TextView(this).apply {
            text = "背屏盯盯 · BackPeek"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            paint.isFakeBoldText = true
        })
        root.addView(TextView(this).apply {
            text = "v1.7.1 · 小米 17 Pro Max 妙享背屏 AI 伴侣 · 多智能体直回与超级岛"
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
            ViewGroup.LayoutParams.MATCH_PARENT, dp(155)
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

        // 2) Human-in-the-loop Interaction & Remote Reply Card
        interactionCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        queueBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#221D11", "#926B1F", 10)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            visibility = View.GONE
        }
        btnQueuePrev = styledButton("< 上一条", primary = false) {
            cycleQueueSelection(-1, reopenDialog = false)
        }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            minHeight = 0
            minimumHeight = 0
        }
        tvQueueIndicator = TextView(this).apply {
            text = "多智能体待回复：1 / 1"
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
        }
        btnQueueNext = styledButton("下一条 >", primary = false) {
            cycleQueueSelection(1, reopenDialog = false)
        }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            minHeight = 0
            minimumHeight = 0
        }
        queueBar.addView(btnQueuePrev, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        queueBar.addView(tvQueueIndicator, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        queueBar.addView(btnQueueNext, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        interactionCard.addView(queueBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        tvInteractionTitle = TextView(this).apply {
            text = "远程回复智能体（当前无待处理请求）"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
        }
        interactionCard.addView(tvInteractionTitle)

        tvInteractionMeta = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(3), 0, 0)
            visibility = View.GONE
        }
        interactionCard.addView(tvInteractionMeta)

        tvInteractionRetryHint = TextView(this).apply {
            background = cardBg("#261B0D", "#F59E0B", 9)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
            setLineSpacing(dp(2).toFloat(), 1.0f)
            visibility = View.GONE
        }
        interactionCard.addView(tvInteractionRetryHint, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        tvInteractionBody = TextView(this).apply {
            text = "当 Antigravity 或 Codex 需要你确认或回复时，完整内容会自动展示在这里。"
            setTextColor(Color.parseColor("#8B93A7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
            setLineSpacing(dp(3).toFloat(), 1.0f)
            setPadding(0, dp(8), 0, dp(10))
            setTextIsSelectable(true)
        }
        interactionCard.addView(tvInteractionBody)

        optionsContainer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        optionsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(optionsContainer)
        }
        interactionCard.addView(optionsScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        val targetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        targetRow.addView(TextView(this).apply {
            text = "回复对象："
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, dp(8), 0)
        })
        btnTargetAgy = styledButton("Antigravity") {
            selectedReplyTarget = "antigravity"
            updateReplyTargetButtons()
        }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        btnTargetCodex = styledButton("Codex") {
            selectedReplyTarget = "codex"
            updateReplyTargetButtons()
        }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        targetRow.addView(btnTargetAgy, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) })
        targetRow.addView(btnTargetCodex)
        updateReplyTargetButtons()
        interactionCard.addView(targetRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        etReplyInput = EditText(this).apply {
            hint = "输入回复内容，直接发给电脑端智能体..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            background = cardBg("#0B0D12", "#262C3D", 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minLines = 2
            maxLines = 4
            gravity = Gravity.TOP or Gravity.START
        }
        interactionCard.addView(etReplyInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val replyActionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnSendReply = styledButton("发送消息给智能体", primary = true) {
            val activeItem = resolveSelectedInteraction(LanClient.getState().pendingInteractions)
            val txt = etReplyInput.text.toString().trim()
            val matchedIdx = if (activeItem != null && cardSelectedOptionIndex != null &&
                activeItem.options.getOrNull(cardSelectedOptionIndex!!) == txt
            ) cardSelectedOptionIndex else null
            sendUserReply(txt, activeItem?.id, matchedIdx, sourceOverride = activeItem?.source)
        }
        btnOpenPopupDialog = styledButton("完整弹窗", primary = false) {
            val list = LanClient.getState().pendingInteractions
            resolveSelectedInteraction(list)?.let { pending ->
                snoozedDialogInteractionIds.remove(pending.id)
                showInteractionPopupDialog(pending, list)
            }
        }.apply { visibility = View.GONE }
        btnDismissInteraction = styledButton("忽略", primary = false) {
            val activeId = selectedQueueInteractionId ?: LanClient.getState().pendingInteraction?.id
            LanClient.dismissInteraction(activeId)
        }.apply { visibility = View.GONE }
        replyActionRow.addView(btnSendReply, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        replyActionRow.addView(btnOpenPopupDialog, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        replyActionRow.addView(btnDismissInteraction, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        interactionCard.addView(replyActionRow)

        btnPressEnterCard = styledButton("补按回车 / 提交（防重复粘贴）", primary = false) {
            val activeItem = resolveSelectedInteraction(LanClient.getState().pendingInteractions) ?: return@styledButton
            tvReplyFeedback.text = "⏳ 正在补发回车 / 提交…"
            tvReplyFeedback.setTextColor(Color.parseColor("#93C5FD"))
            tvReplyFeedback.visibility = View.VISIBLE
            LanClient.sendReply(
                source = activeItem.source,
                text = "",
                interactionId = activeItem.id,
                autoSubmit = true,
                pressEnterOnly = true,
            )
        }.apply { visibility = View.GONE }
        interactionCard.addView(btnPressEnterCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        tvReplyFeedback = TextView(this).apply {
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(8), 0, 0)
        }
        interactionCard.addView(tvReplyFeedback)

        root.addView(interactionCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // 3) Primary Rear Screen Controls
        val btnSendRear = styledButton("投送到背屏 (Display 1)", primary = true) {
            tvLaunchHint.text = "正在投送到背屏并启动独立常亮守护..."
            if (RearSettings.isAlwaysOnEnabled(this) || RearSettings.isCoverProtectEnabled(this)) {
                RearKeepAliveService.startOrRefresh(this)
            }
            RearDisplayLauncher.launchOnRearScreen(this) { _, msg ->
                tvLaunchHint.text = msg
                refreshStatusCards()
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
            styledButton("关闭守护并恢复原背屏") {
                RearKeepAliveService.stopAndRestore(this)
                tvLaunchHint.text = "已停止独立常亮守护并恢复小米原厂背屏"
                root.postDelayed({ refreshStatusCards() }, 400L)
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
            text = "提示：投到背屏后可放心按电源键锁屏；在背屏连点三下可退出。"
            setTextColor(Color.parseColor("#8B93A7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(4), 0, dp(4), dp(14))
        }
        root.addView(tvLaunchHint)

        // 4) Guard, Super Island & Linear Motor Haptics Card
        val guardCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        guardCard.addView(TextView(this).apply {
            text = "背屏守护、超级岛与线性马达设置"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, 0, 0, dp(6))
        })

        val (alwaysRow, alwaysSw) = buildSwitchRow(
            title = "息屏独立常亮守护",
            subtitle = "主屏熄屏/锁屏后，背屏仍独立常亮并保持 Wi-Fi 实时动态同步（需 Shizuku）",
            initialChecked = RearSettings.isAlwaysOnEnabled(this),
        ) { checked ->
            RearSettings.setAlwaysOnEnabled(this, checked)
            syncKeepAliveService()
        }
        swAlwaysOn = alwaysSw
        guardCard.addView(alwaysRow)

        val (coverRow, coverSw) = buildSwitchRow(
            title = "背面遮挡自动熄屏保护（仅背屏）",
            subtitle = "遮挡背面背屏/镜头区 1.2 秒仅熄灭背屏省电，绝不影响正面主屏；移开自动亮起",
            initialChecked = RearSettings.isCoverProtectEnabled(this),
        ) { checked ->
            RearSettings.setCoverProtectEnabled(this, checked)
            syncKeepAliveService()
        }
        swCoverProtect = coverSw
        guardCard.addView(coverRow)

        val (islandRow, islandSw) = buildSwitchRow(
            title = "小米超级岛显示忙碌智能体 Logo",
            subtitle = "忙碌时在超级岛/实时更新胶囊展示 Antigravity 或 Codex 图标与计时，空闲自动撤岛",
            initialChecked = RearSettings.isSuperIslandEnabled(this),
        ) { checked ->
            RearSettings.setSuperIslandEnabled(this, checked)
            if (checked) {
                SuperIslandController.syncState(this, LanClient.getState())
            } else {
                SuperIslandController.cancel(this)
            }
            refreshStatusCards()
        }
        swSuperIsland = islandSw
        guardCard.addView(islandRow)

        val (hapticRow, hapticSw) = buildSwitchRow(
            title = "任务完成线性马达振动",
            subtitle = "调用 X 轴线性马达硬件波形，在任务完成与需要人工操作时提供清脆振感提示",
            initialChecked = RearSettings.isHapticsEnabled(this),
        ) { checked ->
            RearSettings.setHapticsEnabled(this, checked)
        }
        swHaptics = hapticSw
        guardCard.addView(hapticRow)

        val btnTestHaptic = styledButton("试振一下（任务完成三连线性振感）", primary = false) {
            val res = HapticFeedbackHelper.vibrateTaskCompleted(this, force = true)
            Toast.makeText(this, res.detail, Toast.LENGTH_SHORT).show()
        }.apply {
            // Prevent default view touch-haptic from colliding with / canceling our LRA waveform
            isHapticFeedbackEnabled = false
        }
        guardCard.addView(btnTestHaptic, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        tvGuardStatus = TextView(this).apply {
            text = "守护状态：检查中..."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(dp(3).toFloat(), 1.0f)
            setPadding(0, dp(8), 0, 0)
        }
        guardCard.addView(tvGuardStatus)

        tvIslandStatus = TextView(this).apply {
            text = "超级岛通道：检查中..."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(dp(3).toFloat(), 1.0f)
            setPadding(0, dp(6), 0, 0)
        }
        guardCard.addView(tvIslandStatus)

        btnIslandSettings = styledButton("开启系统“实时更新 / 通知”权限", primary = false) {
            SuperIslandController.openPromotionOrNotificationSettings(this)
        }
        guardCard.addView(btnIslandSettings, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        root.addView(guardCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // 5) Shizuku No-Root Card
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

        // 6) Wi-Fi LAN Connection Card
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
            hint = "电脑局域网 IP (如 192.168.1.100)"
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

        // 7) Local Quick Test Card
        val testCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        testCard.addView(TextView(this).apply {
            text = "本地预览测试表情、超级岛与振动"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, dp(10))
        })
        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        testRow.addView(styledButton("常态") { LanClient.setLocalPreviewMood(EyeMood.IDLE, emptyList()) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(6), dp(9), dp(6), dp(9)) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        testRow.addView(styledButton("AGY忙") { LanClient.setLocalPreviewMood(EyeMood.WORKING, listOf("antigravity")) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(6), dp(9), dp(6), dp(9)) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        testRow.addView(styledButton("Codex忙") { LanClient.setLocalPreviewMood(EyeMood.WORKING, listOf("codex")) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(6), dp(9), dp(6), dp(9)) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        testRow.addView(styledButton("疑问弹窗") { LanClient.setLocalPreviewMood(EyeMood.NEEDS_ACTION, listOf("antigravity")) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setPadding(dp(4), dp(9), dp(4), dp(9)) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        testRow.addView(styledButton("完成") { LanClient.setLocalPreviewMood(EyeMood.COMPLETED, listOf("antigravity")) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(6), dp(9), dp(6), dp(9)) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        testCard.addView(testRow)

        val multiTestRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        multiTestRow.addView(
            styledButton("多开：AGY+Codex") {
                LanClient.setLocalPreviewMood(EyeMood.WORKING, listOf("antigravity", "codex"))
            }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setPadding(dp(6), dp(8), dp(6), dp(8)) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
        )
        multiTestRow.addView(
            styledButton("多开：AGY×2") {
                LanClient.setLocalPreviewMood(EyeMood.WORKING, listOf("antigravity", "antigravity"))
            }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setPadding(dp(6), dp(8), dp(6), dp(8)) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
        )
        multiTestRow.addView(
            styledButton("多开：3智能体") {
                LanClient.setLocalPreviewMood(EyeMood.WORKING, listOf("antigravity", "antigravity", "codex"))
            }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setPadding(dp(6), dp(8), dp(6), dp(8)) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        testCard.addView(multiTestRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        root.addView(testCard)

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0B0F"))
            addView(root)
        }
    }
}
