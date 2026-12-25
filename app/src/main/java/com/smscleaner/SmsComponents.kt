package com.smscleaner

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager

/** Incoming text (we are the default SMS app): save it, then notify — quietly if it looks like junk. */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (parts.isNullOrEmpty()) return
        val address = parts[0].displayOriginatingAddress ?: return
        val body = parts.joinToString("") { it.displayMessageBody ?: "" }
        ctx.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, System.currentTimeMillis())
            put(Telephony.Sms.DATE_SENT, parts[0].timestampMillis)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
        })
        val toks = features(address, body)
        val junk = Brain.use(ctx) { it.model.flags(toks, it.model.pJunk(toks)) }
        Notifier.show(ctx, address, body, junk)
    }
}

object Notifier {
    private const val MAIN = "messages"
    private const val JUNK = "likely_junk"

    fun show(ctx: Context, address: String, body: String, junk: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(MAIN, "Messages", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(JUNK, "Likely junk (silent)", NotificationManager.IMPORTANCE_MIN))
        val threadId = Telephony.Threads.getOrCreateThreadId(ctx, address)
        val open = PendingIntent.getActivity(ctx, threadId.toInt(), ThreadActivity.intent(ctx, address),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(threadId.toInt(), Notification.Builder(ctx, if (junk) JUNK else MAIN)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(Brain.name(ctx, address) + if (junk) " · likely junk" else "")
            .setContentText(SmsParser.parse(address, body)?.summary ?: body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }

    fun cancel(ctx: Context, threadId: Long) = ctx.getSystemService(NotificationManager::class.java).cancel(threadId.toInt())
}

object SmsSender {
    /** Saves the text in Sent, sends it, and marks it failed if the network rejects it. */
    fun send(ctx: Context, address: String, body: String) {
        val uri = ctx.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, System.currentTimeMillis())
            put(Telephony.Sms.READ, 1)
        }) ?: return
        @Suppress("DEPRECATION")
        val sm = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        val parts = sm.divideMessage(body)
        val sent = PendingIntent.getBroadcast(ctx, ContentUris.parseId(uri).toInt(),
            Intent(ctx, SentStatusReceiver::class.java).setData(uri), PendingIntent.FLAG_IMMUTABLE)
        sm.sendMultipartTextMessage(address, null, parts, ArrayList(List(parts.size) { sent }), null)
    }
}

class SentStatusReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val uri = intent.data ?: return
        if (resultCode != Activity.RESULT_OK) ctx.contentResolver.update(uri,
            ContentValues().apply { put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED) }, null, null)
    }
}

// shortcut: picture messages (MMS) are not supported; they are not downloaded while this is the default SMS app.
class WapPushReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = Unit
}

/** "Reply with a message" when rejecting a call. */
class RespondService : Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val address = intent?.data?.schemeSpecificPart?.substringBefore('?')
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        if (!address.isNullOrBlank() && !text.isNullOrBlank()) SmsSender.send(this, address, text)
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
