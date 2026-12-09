package com.xiaomieyes.rear

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Handles direct inline RemoteInput replies, 1-tap option picks, and dismiss actions
 * triggered directly from the high-priority heads-up interaction popup notification.
 */
class InteractionReplyReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_INLINE_REPLY = "com.xiaomieyes.rear.ACTION_INLINE_REPLY"
        const val ACTION_QUICK_OPTION = "com.xiaomieyes.rear.ACTION_QUICK_OPTION"
        const val ACTION_DISMISS_INTERACTION = "com.xiaomieyes.rear.ACTION_DISMISS_INTERACTION"

        const val KEY_REPLY_TEXT = "key_inline_reply_text"
        const val EXTRA_SOURCE = "extra_source"
        const val EXTRA_INTERACTION_ID = "extra_interaction_id"
        const val EXTRA_OPTION_TEXT = "extra_option_text"
        const val EXTRA_OPTION_INDEX = "extra_option_index"
    }

    override fun onReceive(context: Context, intent: Intent) {
        LanClient.ensureStarted(context)
        val source = intent.getStringExtra(EXTRA_SOURCE).orEmpty().ifBlank { "antigravity" }
        val interactionId = intent.getStringExtra(EXTRA_INTERACTION_ID)
        val srcLabel = if (source == "codex") "Codex" else "Antigravity"

        when (intent.action) {
            ACTION_INLINE_REPLY -> {
                val results = RemoteInput.getResultsFromIntent(intent)
                val text = results?.getCharSequence(KEY_REPLY_TEXT)?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    LanClient.sendReply(
                        source = source,
                        text = text,
                        interactionId = interactionId,
                        autoSubmit = true,
                    )
                    SuperIslandController.cancelInteractionPopup(context)
                    Toast.makeText(context, "正在投递回复给 $srcLabel…", Toast.LENGTH_SHORT).show()
                }
            }
            ACTION_QUICK_OPTION -> {
                val opt = intent.getStringExtra(EXTRA_OPTION_TEXT)?.trim().orEmpty()
                val optIdx = intent.getIntExtra(EXTRA_OPTION_INDEX, -1).takeIf { it >= 0 }
                if (opt.isNotEmpty()) {
                    LanClient.sendReply(
                        source = source,
                        text = opt,
                        interactionId = interactionId,
                        autoSubmit = true,
                        optionIndex = optIdx,
                    )
                    SuperIslandController.cancelInteractionPopup(context)
                    Toast.makeText(context, "正在提交选项：$opt", Toast.LENGTH_SHORT).show()
                }
            }
            ACTION_DISMISS_INTERACTION -> {
                LanClient.dismissInteraction(interactionId)
                SuperIslandController.cancelInteractionPopup(context)
            }
        }
    }
}
