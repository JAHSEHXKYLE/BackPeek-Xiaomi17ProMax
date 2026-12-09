package com.xiaomieyes.rear

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Publishes AI task status (Antigravity / Codex) to Xiaomi Super Island & Android 16 Live Updates
 * using strictly documented, official APIs:
 *
 * - Always prominently displays the currently busy / waiting agent's brand logo
 *   (Antigravity, Codex, or side-by-side dual logo when both are running) across:
 *   smallIslandArea, bigIslandArea, tickerPic, aodPic, and status-bar smallIcon.
 * - Handles WORKING (busy logo + live timer), NEEDS_ACTION (agent logo + amber "需要操作" tap-to-reply),
 *   COMPLETED (agent logo + green "已完成 ✓"), and auto-cancels on IDLE.
 */
object SuperIslandController {
    private const val CHANNEL_ID = "ai_super_island_status"
    private const val NOTIF_ID = 3026
    private const val INTERACTION_CHANNEL_ID = "ai_agent_interaction_popup"
    private const val INTERACTION_NOTIF_ID = 3027

    private const val FOCUS_PARAM = "miui.focus.param"
    private const val FOCUS_PICS = "miui.focus.pics"
    private const val PIC_LOGO = "miui.focus.pic_ai_logo"
    private const val PIC_PRIMARY = "miui.focus.pic_ai_primary"
    private const val ISLAND_UPDATE_NO_FLOAT = "miui.island.updateNoFloat"
    private const val ISLAND_FIRST_FLOAT = "miui.island.firstFloat"
    private const val MIUI_ENABLE_FLOAT = "miui.enableFloat"

    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    private const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"
    private const val ACTION_MANAGE_PROMOTION = "android.settings.MANAGE_APP_NOTIFICATION_PROMOTION_SETTINGS"

    private var lastMood: EyeMood = EyeMood.IDLE
    private var lastSources: List<String> = emptyList()
    private var lastInteractionId: String? = null
    private var lastPendingCount: Int = 0
    private var lastPopupSig: String? = null
    private var workingStartedAtMs: Long = 0L
    private var channelCreated = false
    private var interactionChannelCreated = false

    data class CapabilityStatus(
        val postNotificationsGranted: Boolean,
        val promotedLiveUpdatesAllowed: Boolean,
        val xiaomiFocusAllowed: Boolean,
        val focusProtocolVersion: Int,
    )

    fun checkCapability(context: Context): CapabilityStatus {
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val nm = context.getSystemService(NotificationManager::class.java)
        val promotedOk = if (Build.VERSION.SDK_INT >= 36 && nm != null) {
            runCatching {
                val m = NotificationManager::class.java.getMethod("canPostPromotedNotifications")
                (m.invoke(nm) as? Boolean) == true
            }.getOrDefault(false)
        } else {
            false
        }

        val xiaomiFocusOk = runCatching {
            val uri = Uri.parse("content://miui.statusbar.notification.public")
            val extras = Bundle().apply { putString("package", context.packageName) }
            val result = context.contentResolver.call(uri, "canShowFocus", null, extras)
            result?.getBoolean("canShowFocus", false) ?: false
        }.getOrDefault(false)

        val protocolVer = runCatching {
            Settings.System.getInt(context.contentResolver, "notification_focus_protocol", 0)
        }.getOrDefault(0)

        return CapabilityStatus(
            postNotificationsGranted = notifOk,
            promotedLiveUpdatesAllowed = promotedOk,
            xiaomiFocusAllowed = xiaomiFocusOk,
            focusProtocolVersion = protocolVer,
        )
    }

    fun openPromotionOrNotificationSettings(context: Context) {
        val intents = listOf(
            Intent(ACTION_MANAGE_PROMOTION).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        for (intent in intents) {
            try {
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }

    fun syncState(context: Context, state: ConnectionState) {
        val pendingCount = state.pendingInteractions.size
        val interaction = state.pendingInteraction
        // Always manage the dedicated heads-up quick-reply banner regardless of Super Island toggle
        if (interaction != null) {
            val sig = "${interaction.id}#$pendingCount"
            if (sig != lastPopupSig) {
                lastPopupSig = sig
                postInteractionPopupNotification(context, interaction, pendingCount)
            }
        } else if (lastPopupSig != null) {
            lastPopupSig = null
            cancelInteractionPopup(context)
        }

        if (!RearSettings.isSuperIslandEnabled(context)) {
            cancel(context)
            return
        }
        val effectiveMood = if (interaction != null) {
            EyeMood.NEEDS_ACTION
        } else {
            state.mood
        }

        val effectiveSources = when {
            state.displaySources.isNotEmpty() -> state.displaySources
            state.pendingInteractions.isNotEmpty() -> state.pendingInteractions.map { it.source }.filter { it == "antigravity" || it == "codex" }
            else -> emptyList()
        }

        if (effectiveMood == EyeMood.IDLE && interaction == null) {
            if (lastMood != EyeMood.IDLE || lastInteractionId != null || lastPendingCount != 0) {
                lastMood = EyeMood.IDLE
                lastSources = emptyList()
                lastInteractionId = null
                lastPendingCount = 0
                workingStartedAtMs = 0L
                cancel(context)
            }
            return
        }

        if (effectiveMood == EyeMood.WORKING && lastMood != EyeMood.WORKING) {
            workingStartedAtMs = System.currentTimeMillis()
        }

        val intId = interaction?.id
        val firstFrame = (lastMood == EyeMood.IDLE) || (effectiveMood != lastMood) || (intId != null && intId != lastInteractionId)
        if (effectiveMood == lastMood && effectiveSources == lastSources && intId == lastInteractionId && pendingCount == lastPendingCount) return

        lastMood = effectiveMood
        lastSources = effectiveSources
        lastInteractionId = intId
        lastPendingCount = pendingCount
        postIsland(context, effectiveMood, effectiveSources, interaction, pendingCount, firstFrame)
    }

    fun cancel(context: Context) {
        lastMood = EyeMood.IDLE
        lastSources = emptyList()
        lastInteractionId = null
        lastPendingCount = 0
        workingStartedAtMs = 0L
        try {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        } catch (_: Exception) {
        }
    }

    fun cancelInteractionPopup(context: Context) {
        lastPopupSig = null
        try {
            context.getSystemService(NotificationManager::class.java)?.cancel(INTERACTION_NOTIF_ID)
        } catch (_: Exception) {
        }
    }

    private fun ensureInteractionChannel(context: Context) {
        if (interactionChannelCreated) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                INTERACTION_CHANNEL_ID,
                "智能体提问与快捷回复弹窗",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "当 Antigravity 或 Codex 提出问题或选项时弹出横幅，支持直接回复或一键点选"
                enableVibration(false)
                setShowBadge(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
        interactionChannelCreated = true
    }

    /**
     * Posts a high-priority heads-up popup notification with inline RemoteInput reply &
     * 1-tap quick option action so the user can reply even while using another app.
     * Tapping the banner opens MainActivity directly into the modal Reply Popup Dialog.
     */
    private fun postInteractionPopupNotification(
        context: Context,
        interaction: PendingInteraction,
        pendingCount: Int = 1,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureInteractionChannel(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        val srcLabel = if (interaction.source == "codex") "Codex" else "Antigravity"
        val queueTag = if (pendingCount > 1) "[共${pendingCount}条] " else ""
        val title = queueTag + interaction.title.ifBlank { "$srcLabel 需要你的回复" }
        val body = interaction.content.ifBlank { "点击打开弹窗查看完整内容并回复智能体" }
        val accentColor = Color.parseColor("#FBBF24")
        val logoBmp = renderAgentLogoBitmap(context, listOf(interaction.source), accentColor)
        val smallRes = if (interaction.source == "codex") R.drawable.ic_logo_codex else R.drawable.ic_logo_antigravity

        val openDialogIntent = PendingIntent.getActivity(
            context,
            INTERACTION_NOTIF_ID,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("open_reply_popup", true)
                putExtra("focus_reply", true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val remoteInput = RemoteInput.Builder(InteractionReplyReceiver.KEY_REPLY_TEXT)
            .setLabel("输入回复给 $srcLabel...")
            .build()
        val inlineFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val inlinePending = PendingIntent.getBroadcast(
            context,
            INTERACTION_NOTIF_ID + 10,
            Intent(context, InteractionReplyReceiver::class.java).apply {
                action = InteractionReplyReceiver.ACTION_INLINE_REPLY
                putExtra(InteractionReplyReceiver.EXTRA_SOURCE, interaction.source)
                putExtra(InteractionReplyReceiver.EXTRA_INTERACTION_ID, interaction.id)
            },
            inlineFlags,
        )
        val inlineAction = Notification.Action.Builder(
            Icon.createWithResource(context, smallRes),
            "直接回复",
            inlinePending,
        ).addRemoteInput(remoteInput).build()

        val dismissPending = PendingIntent.getBroadcast(
            context,
            INTERACTION_NOTIF_ID + 30,
            Intent(context, InteractionReplyReceiver::class.java).apply {
                action = InteractionReplyReceiver.ACTION_DISMISS_INTERACTION
                putExtra(InteractionReplyReceiver.EXTRA_SOURCE, interaction.source)
                putExtra(InteractionReplyReceiver.EXTRA_INTERACTION_ID, interaction.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = Notification.Builder(context, INTERACTION_CHANNEL_ID)
            .setSmallIcon(smallRes)
            .setLargeIcon(logoBmp)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body).setBigContentTitle(title))
            .setContentIntent(openDialogIntent)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setColor(accentColor)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        if (!interaction.commandApproval) {
            builder.addAction(inlineAction)
            // Add first quick option directly on the heads-up banner for instant 1-tap choice
            val firstOpt = interaction.options.firstOrNull()?.trim()
            if (!firstOpt.isNullOrEmpty()) {
                val optPending = PendingIntent.getBroadcast(
                    context,
                    INTERACTION_NOTIF_ID + 20,
                    Intent(context, InteractionReplyReceiver::class.java).apply {
                        action = InteractionReplyReceiver.ACTION_QUICK_OPTION
                        putExtra(InteractionReplyReceiver.EXTRA_SOURCE, interaction.source)
                        putExtra(InteractionReplyReceiver.EXTRA_INTERACTION_ID, interaction.id)
                        putExtra(InteractionReplyReceiver.EXTRA_OPTION_TEXT, firstOpt)
                        putExtra(InteractionReplyReceiver.EXTRA_OPTION_INDEX, 0)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val shortLabel = if (firstOpt.length > 10) firstOpt.take(9) + "…" else firstOpt
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(context, smallRes),
                        shortLabel,
                        optPending,
                    ).build()
                )
            }
        }

        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(context, R.drawable.ic_tile_eyes),
                "忽略",
                dismissPending,
            ).build()
        )

        try {
            nm.notify(INTERACTION_NOTIF_ID, builder.build())
        } catch (_: Exception) {
        }
    }

    private fun ensureChannel(context: Context) {
        if (channelCreated) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AI 任务超级岛状态",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "在小米超级岛与实时更新胶囊中显示正在忙碌的 Antigravity / Codex 图标与状态"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
        channelCreated = true
    }

    private fun postIsland(
        context: Context,
        mood: EyeMood,
        sources: List<String>,
        interaction: PendingInteraction?,
        pendingCount: Int,
        firstFrame: Boolean,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        ensureChannel(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        val appLabel = formatSourceTitle(sources)
        val shortName = formatShortSource(sources)
        val isWorking = mood == EyeMood.WORKING
        val isNeedsAction = mood == EyeMood.NEEDS_ACTION

        val title = when {
            isNeedsAction -> interaction?.title?.ifBlank { "$appLabel 需要人工操作" } ?: "$appLabel 需要人工操作"
            isWorking -> "$appLabel 工作中"
            else -> "$appLabel 任务完成"
        }
        val subtitle = when {
            isNeedsAction -> interaction?.content?.replace('\n', ' ')?.take(80)?.ifBlank { "点击打开回复智能体" } ?: "点击打开回复智能体"
            isWorking -> "AI 正在执行任务 · 点击查看"
            else -> "本轮任务已完成 ✓"
        }
        val statusBadge = when {
            isNeedsAction && pendingCount > 1 -> "${pendingCount}条待回复"
            isNeedsAction -> "需要操作"
            isWorking -> "忙碌中"
            else -> "已完成 ✓"
        }
        val shortChip = when {
            isNeedsAction && pendingCount > 1 -> "${pendingCount}待复"
            isNeedsAction -> "需回复"
            isWorking -> shortName
            else -> "已完成 ✓"
        }
        val accentHex = when {
            isNeedsAction -> "#FBBF24"
            isWorking -> "#60A5FA"
            else -> "#34D399"
        }
        val accentColor = Color.parseColor(accentHex)

        // Status-bar / Android 16 Live Update small icon:
        // When 2+ agents are running simultaneously, compose ALL their monochrome logos into the
        // small icon bitmap instead of collapsing to only a single logo!
        val smallIcon: Icon = if (sources.size >= 2) {
            Icon.createWithBitmap(renderSmallMultiLogoBitmap(context, sources))
        } else {
            val singleRes = when (sources.firstOrNull()) {
                "codex" -> R.drawable.ic_logo_codex
                "antigravity" -> R.drawable.ic_logo_antigravity
                else -> R.drawable.ic_tile_eyes
            }
            Icon.createWithResource(context, singleRes)
        }

        // High-contrast crisp multi-agent logo bitmap for Super Island Small/Big areas, ticker & AOD
        val agentLogoBmp = renderAgentLogoBitmap(context, sources, accentColor)
        val agentIcon = Icon.createWithBitmap(agentLogoBmp)

        val focusJson = buildXiaomiFocusJson(
            appLabel = appLabel,
            title = title,
            subtitle = subtitle,
            statusBadge = statusBadge,
            accentHex = accentHex,
            isWorking = isWorking,
            isNeedsAction = isNeedsAction,
            firstFrame = firstFrame,
        )

        // Bind BOTH PIC_LOGO and PIC_PRIMARY to the exact busy agent logo so every island slot shows it!
        val picsBundle = Bundle().apply {
            putParcelable(PIC_LOGO, agentIcon)
            putParcelable(PIC_PRIMARY, agentIcon)
        }

        val extras = Bundle().apply {
            putString(FOCUS_PARAM, focusJson)
            putBundle(FOCUS_PICS, picsBundle)
            putBoolean(ISLAND_UPDATE_NO_FLOAT, !firstFrame)
            putBoolean(ISLAND_FIRST_FLOAT, firstFrame)
            putBoolean(MIUI_ENABLE_FLOAT, firstFrame)
            // Official Android 16 Promoted Ongoing Notification extras
            putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
            putCharSequence(EXTRA_SHORT_CRITICAL_TEXT, shortChip)
        }

        val openIntent = PendingIntent.getActivity(
            context,
            NOTIF_ID,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                if (isNeedsAction) {
                    putExtra("open_reply_popup", true)
                    putExtra("focus_reply", true)
                }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setLargeIcon(agentLogoBmp)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setSubText(appLabel)
            .setContentIntent(openIntent)
            .setCategory(if (isNeedsAction) Notification.CATEGORY_MESSAGE else Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(!isNeedsAction)
            .setAutoCancel(false)
            .setColor(accentColor)
            .setColorized(false)
            .addExtras(extras)

        when {
            isWorking -> {
                val startMs = if (workingStartedAtMs > 0L) workingStartedAtMs else System.currentTimeMillis()
                builder.setShowWhen(true)
                builder.setWhen(startMs)
                builder.setUsesChronometer(true)
                builder.setProgress(0, 0, true)
            }
            isNeedsAction -> {
                builder.setShowWhen(true)
                builder.setWhen(System.currentTimeMillis())
                builder.setUsesChronometer(false)
            }
            else -> {
                builder.setShowWhen(false)
                builder.setUsesChronometer(false)
                builder.setProgress(100, 100, false)
                builder.setTimeoutAfter(12_000L)
            }
        }

        if (Build.VERSION.SDK_INT >= 36) {
            runCatching {
                Notification.Builder::class.java
                    .getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                    .invoke(builder, true)
            }
            runCatching {
                Notification.Builder::class.java
                    .getMethod("setShortCriticalText", String::class.java)
                    .invoke(builder, shortChip)
            }
        }

        try {
            nm.notify(NOTIF_ID, builder.build())
        } catch (_: Exception) {
        }
    }

    private fun buildXiaomiFocusJson(
        appLabel: String,
        title: String,
        subtitle: String,
        statusBadge: String,
        accentHex: String,
        isWorking: Boolean,
        isNeedsAction: Boolean,
        firstFrame: Boolean,
    ): String {
        val leftArea = JSONObject()
            .put("type", 1)
            .put("picInfo", JSONObject().put("type", 1).put("pic", PIC_PRIMARY))
            .put(
                "textInfo",
                JSONObject()
                    .put("title", appLabel)
                    .put("narrowFont", true)
                    .put("showHighlightColor", false)
            )

        val bigIslandArea = JSONObject().put("imageTextInfoLeft", leftArea)
        if (isWorking) {
            val startMs = if (workingStartedAtMs > 0L) workingStartedAtMs else System.currentTimeMillis()
            bigIslandArea.put(
                "sameWidthDigitInfo",
                JSONObject()
                    .put("content", "忙碌中")
                    .put(
                        "timerInfo",
                        JSONObject()
                            .put("timerType", 1)
                            .put("timerWhen", startMs)
                            .put("timerSystemCurrent", System.currentTimeMillis())
                    )
                    .put("showHighlightColor", true)
            )
        } else {
            bigIslandArea.put(
                "textInfo",
                JSONObject()
                    .put("title", statusBadge)
                    .put("narrowFont", true)
                    .put("showHighlightColor", true)
            )
        }

        // Small island prominently shows the busy agent's crisp Logo!
        val smallIslandArea = JSONObject().put(
            "picInfo",
            JSONObject().put("type", 1).put("pic", PIC_PRIMARY)
        )

        val paramIsland = JSONObject()
            .put("islandProperty", 1)
            .put("islandOrder", false)
            .put("highlightColor", accentHex)
            .put("bigIslandArea", bigIslandArea)
            .put("smallIslandArea", smallIslandArea)
            .put("islandTimeout", if (isWorking || isNeedsAction) 3600 else 12)

        val iconTextInfo = JSONObject()
            .put("title", title)
            .put("content", subtitle)
            .put("colorTitle", accentHex)
            .put("colorTitleDark", accentHex)
            .put(
                "animIconInfo",
                JSONObject()
                    .put("type", 0)
                    .put("src", PIC_PRIMARY)
                    .put("srcDark", PIC_PRIMARY)
            )

        val paramV2 = JSONObject()
            .put("protocol", 1)
            .put("business", "ai_assistant_status")
            .put("ticker", title)
            .put("tickerPic", PIC_PRIMARY)
            .put("aodTitle", title)
            .put("aodPic", PIC_PRIMARY)
            .put("updatable", true)
            .put("reopen", "close")
            .put("enableFloat", firstFrame)
            .put("islandFirstFloat", firstFrame)
            .put("iconTextInfo", iconTextInfo)
            .put("param_island", paramIsland)

        return JSONObject().put("param_v2", paramV2).toString()
    }

    private fun formatSourceTitle(sources: List<String>): String {
        val agy = sources.count { it == "antigravity" }
        val codex = sources.count { it == "codex" }
        return when {
            agy > 0 && codex > 0 -> {
                val aPart = if (agy > 1) "AGY×$agy" else "AGY"
                val cPart = if (codex > 1) "Codex×$codex" else "Codex"
                "$aPart + $cPart"
            }
            agy > 1 -> "Antigravity ×$agy"
            agy == 1 -> "Antigravity"
            codex > 1 -> "Codex ×$codex"
            codex == 1 -> "Codex"
            else -> "AI 助手"
        }
    }

    private fun formatShortSource(sources: List<String>): String {
        val agy = sources.count { it == "antigravity" }
        val codex = sources.count { it == "codex" }
        return when {
            agy > 0 && codex > 0 && (agy + codex) == 2 -> "AGY+CDX"
            agy + codex >= 3 -> "${agy + codex}智能体"
            agy > 1 -> "AGY×$agy"
            codex > 1 -> "CDX×$codex"
            codex == 1 -> "Codex 忙碌"
            agy == 1 -> "AGY 忙碌"
            else -> "AI 忙碌"
        }
    }

    private fun drawableForSource(context: Context, src: String) = when (src) {
        "codex" -> ContextCompat.getDrawable(context, R.drawable.ic_logo_codex)?.mutate()
        "antigravity" -> ContextCompat.getDrawable(context, R.drawable.ic_logo_antigravity)?.mutate()
        else -> ContextCompat.getDrawable(context, R.drawable.ic_tile_eyes)?.mutate()
    }

    /**
     * Renders a crisp monochrome white-on-transparent smallIcon bitmap containing ALL concurrently
     * active agent logos (2 side-by-side, 3 triangle, 4+ 2x2 grid) for status bar & Android 16 Live Updates.
     */
    private fun renderSmallMultiLogoBitmap(context: Context, sources: List<String>): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val items = sources.take(4)

        when (items.size) {
            2 -> {
                val iconSz = 45
                val top = (size - iconSz) / 2
                drawableForSource(context, items[0])?.apply {
                    setBounds(1, top, 1 + iconSz, top + iconSz)
                    draw(canvas)
                }
                drawableForSource(context, items[1])?.apply {
                    setBounds(size - 1 - iconSz, top, size - 1, top + iconSz)
                    draw(canvas)
                }
            }
            3 -> {
                val iconSz = 42
                drawableForSource(context, items[0])?.apply {
                    setBounds(4, 4, 4 + iconSz, 4 + iconSz)
                    draw(canvas)
                }
                drawableForSource(context, items[1])?.apply {
                    setBounds(size - 4 - iconSz, 4, size - 4, 4 + iconSz)
                    draw(canvas)
                }
                val bottomLeft = (size - iconSz) / 2
                drawableForSource(context, items[2])?.apply {
                    setBounds(bottomLeft, size - 4 - iconSz, bottomLeft + iconSz, size - 4)
                    draw(canvas)
                }
            }
            else -> {
                val iconSz = 42
                val coords = arrayOf(
                    4 to 4,
                    (size - 4 - iconSz) to 4,
                    4 to (size - 4 - iconSz),
                    (size - 4 - iconSz) to (size - 4 - iconSz),
                )
                items.forEachIndexed { idx, src ->
                    val (lx, ty) = coords[idx]
                    drawableForSource(context, src)?.apply {
                        setBounds(lx, ty, lx + iconSz, ty + iconSz)
                        draw(canvas)
                    }
                }
            }
        }
        return bmp
    }

    /**
     * Renders a crisp, high-visibility circular brand badge of ALL busy agent instance(s)
     * (1 centered, 2 side-by-side, 3 triangle, 4 2x2 grid, 5+ 3 logos + "+N").
     */
    private fun renderAgentLogoBitmap(context: Context, sources: List<String>, ringColor: Int): Bitmap {
        val size = 160
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D1017")
            style = Paint.Style.FILL
        }
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ringColor
            alpha = 225
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawCircle(size * 0.5f, size * 0.5f, size * 0.47f, bgPaint)
        canvas.drawCircle(size * 0.5f, size * 0.5f, size * 0.45f, ringPaint)

        val list = if (sources.isNotEmpty()) sources else listOf("eyes")
        when {
            list.size == 1 -> {
                val pad = (size * 0.15f).toInt()
                drawableForSource(context, list[0])?.apply {
                    setBounds(pad, pad, size - pad, size - pad)
                    draw(canvas)
                }
            }
            list.size == 2 -> {
                val iconSize = (size * 0.39f).toInt() // 62px each
                val gap = 6
                val totalW = iconSize * 2 + gap
                val startX = (size - totalW) / 2
                val top = (size - iconSize) / 2
                drawableForSource(context, list[0])?.apply {
                    setBounds(startX, top, startX + iconSize, top + iconSize)
                    draw(canvas)
                }
                drawableForSource(context, list[1])?.apply {
                    setBounds(startX + iconSize + gap, top, startX + totalW, top + iconSize)
                    draw(canvas)
                }
            }
            list.size == 3 -> {
                val iconSize = (size * 0.33f).toInt() // 52px
                val gap = 8
                val rowW = iconSize * 2 + gap
                val rowX = (size - rowW) / 2
                val topY = (size * 0.17f).toInt()
                val botY = (size * 0.53f).toInt()
                drawableForSource(context, list[0])?.apply {
                    setBounds(rowX, topY, rowX + iconSize, topY + iconSize)
                    draw(canvas)
                }
                drawableForSource(context, list[1])?.apply {
                    setBounds(rowX + iconSize + gap, topY, rowX + rowW, topY + iconSize)
                    draw(canvas)
                }
                val midX = (size - iconSize) / 2
                drawableForSource(context, list[2])?.apply {
                    setBounds(midX, botY, midX + iconSize, botY + iconSize)
                    draw(canvas)
                }
            }
            else -> {
                val iconSize = (size * 0.31f).toInt() // 49px
                val gap = 8
                val gridSpan = iconSize * 2 + gap
                val start = (size - gridSpan) / 2
                val cells = arrayOf(
                    start to start,
                    (start + iconSize + gap) to start,
                    start to (start + iconSize + gap),
                    (start + iconSize + gap) to (start + iconSize + gap),
                )
                val showCount = if (list.size == 4) 4 else 3
                for (i in 0 until showCount) {
                    val (cx, cy) = cells[i]
                    drawableForSource(context, list[i])?.apply {
                        setBounds(cx, cy, cx + iconSize, cy + iconSize)
                        draw(canvas)
                    }
                }
                if (list.size > 4) {
                    val (cx, cy) = cells[3]
                    val extraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        textSize = iconSize * 0.62f
                        textAlign = Paint.Align.CENTER
                        isFakeBoldText = true
                    }
                    val fm = extraPaint.fontMetrics
                    val baseY = cy + iconSize * 0.5f - (fm.ascent + fm.descent) * 0.5f
                    canvas.drawText("+${list.size - 3}", cx + iconSize * 0.5f, baseY, extraPaint)
                }
            }
        }
        return bmp
    }
}
