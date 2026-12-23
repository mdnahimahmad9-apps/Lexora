package com.lexora.app.engine

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle

object HandsFreeReplyEngine {

    data class PendingReplyTarget(
        val packageName: String,
        val appName: String,
        val sender: String,
        val actionIntent: PendingIntent,
        val remoteInputs: Array<RemoteInput>,
        val capturedAtMs: Long
    )

    @Volatile
    private var latestTarget: PendingReplyTarget? = null

    fun captureReplyTarget(
        packageName: String,
        appName: String,
        sender: String,
        notification: Notification
    ) {
        val actions = notification.actions ?: return
        for (act in actions) {
            val inputs = act.remoteInputs
            val pi = act.actionIntent
            if (inputs != null && inputs.isNotEmpty() && pi != null) {
                latestTarget = PendingReplyTarget(
                    packageName = packageName,
                    appName = appName,
                    sender = sender.ifBlank { appName },
                    actionIntent = pi,
                    remoteInputs = inputs,
                    capturedAtMs = System.currentTimeMillis()
                )
                return
            }
        }
    }

    fun hasFreshReplyTarget(): Boolean {
        val target = latestTarget ?: return false
        return (System.currentTimeMillis() - target.capturedAtMs) <= 180_000L
    }

    fun sendQuickReply(context: Context, replyText: String): Pair<Boolean, String> {
        val target = latestTarget ?: return false to ""
        if ((System.currentTimeMillis() - target.capturedAtMs) > 180_000L) {
            latestTarget = null
            return false to ""
        }
        val cleanReply = replyText.trim()
        if (cleanReply.isEmpty()) return false to ""

        return runCatching {
            val fillIntent = Intent()
            val results = Bundle().apply {
                for (ri in target.remoteInputs) {
                    putCharSequence(ri.resultKey, cleanReply)
                }
            }
            RemoteInput.addResultsToIntent(target.remoteInputs, fillIntent, results)
            target.actionIntent.send(context.applicationContext, 0, fillIntent)
            latestTarget = null
            true to target.sender
        }.getOrDefault(false to "")
    }
}
