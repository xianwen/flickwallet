package app.flickwallet.notify

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.flickwallet.MainActivity
import app.flickwallet.R
import app.flickwallet.data.notify.Incoming
import app.flickwallet.data.notify.IncomingNotices
import app.flickwallet.data.store.Store

object NotifyPrefs {
    const val ENABLED = "notifications_enabled"
    const val PROMPTED = "notif_prompted"
    const val SYSTEM_ASKED = "notif_system_asked"
    const val PROMPT_PENDING = "notif_prompt_pending"

    fun promptDue(c: Context): Boolean {
        val p = prefs(c)
        return Build.VERSION.SDK_INT >= 33 && enabled(c) && !p.getBoolean(PROMPTED, false) && p.getBoolean(PROMPT_PENDING, false) && !systemAllowed(c)
    }

    fun markPrompted(c: Context) = prefs(c).edit().putBoolean(PROMPTED, true).putBoolean(PROMPT_PENDING, false).apply()

    fun enabled(c: Context) = prefs(c).getBoolean(ENABLED, true)

    fun systemAllowed(c: Context): Boolean =
        c.getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    fun allowed(c: Context) = enabled(c) && systemAllowed(c)

    fun androidSettings(c: Context): Intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun tapToken(c: Context): String {
        val p = prefs(c)
        p.getString(TAP_TOKEN, null)?.let { return it }
        val t = java.util.UUID.randomUUID().toString()
        p.edit().putString(TAP_TOKEN, t).apply()
        return t
    }

    private const val TAP_TOKEN = "notify_tap_token"

    fun prefs(c: Context) = c.applicationContext.getSharedPreferences("flick", Context.MODE_PRIVATE)
}

class TxNotifier(
    private val context: Context,
    private val store: () -> Store,
    private val walletName: (Long) -> String?,
    private val onScreen: (Long) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val notices by lazy { IncomingNotices(store(), now) }
    private val lock = Mutex()

    val promptChanges = kotlinx.coroutines.flow.MutableStateFlow(0)
    private var watch: Job? = null
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @OptIn(FlowPreview::class)
    fun watch(scope: CoroutineScope) {
        if (watch?.isActive == true) return
        watch = scope.launch {
            store().transactionChanges().debounce(DEBOUNCE_MS).collect { runCatching { run() } }
        }
    }

    suspend fun run() = lock.withLock {
        val allowed = NotifyPrefs.allowed(context)
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            var arrivedUnasked = false
            val list = notices.take({ id -> !allowed || onScreen(id) }) { if (!allowed) arrivedUnasked = true }
            post(list, arrivedUnasked)
        }
    }

    private fun post(list: List<Incoming>, arrivedUnasked: Boolean) {
        if (arrivedUnasked && NotifyPrefs.enabled(context) && !NotifyPrefs.prefs(context).getBoolean(NotifyPrefs.PROMPTED, false)) {
            NotifyPrefs.prefs(context).edit().putBoolean(NotifyPrefs.PROMPT_PENDING, true).apply()
            promptChanges.value++
        }
        if (list.isEmpty()) return
        ensureChannel()
        val newest = list.maxBy { it.at }
        list.forEach { manager.notify(idOf(it), child(it, alert = it === newest)) }
        list.map { it.walletId }.distinct().forEach(::rebuildSummary)
    }

    fun opened(walletId: Long, notificationId: Int) {
        manager.cancel(notificationId)
        rebuildSummary(walletId)
    }

    fun clearWallet(walletId: Long) {
        children(groupOf(walletId)).forEach { manager.cancel(it.id) }
        manager.cancel(summaryId(walletId))
    }

    fun clearAll() = manager.cancelAll()

    private fun child(i: Incoming, alert: Boolean): Notification {
        val name = walletName(i.walletId) ?: ""
        val title = NotifyText.title(i)
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_received)
            .setContentTitle(title)
            .setContentText(NotifyText.body(i, name, now(), ZoneId.systemDefault()))
            .setContentIntent(tap(i.walletId, i.rowId, idOf(i)))
            .setGroup(groupOf(i.walletId))
            .setGroupAlertBehavior(if (alert) Notification.GROUP_ALERT_CHILDREN else Notification.GROUP_ALERT_SUMMARY)
            .setOnlyAlertOnce(true)
            .apply { i.knownAt?.let { setWhen(it) } }
            .setShowWhen(true)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(NotifyText.PUBLIC_TITLE, i.knownAt))
            .addExtras(android.os.Bundle().apply { putString(EXTRA_TITLE, NotifyText.line(i)) })
            .build()
    }

    private fun rebuildSummary(walletId: Long) {
        val kids = children(groupOf(walletId))
        if (kids.size < 2) {
            manager.cancel(summaryId(walletId))
            return
        }
        val style = Notification.InboxStyle()
        kids.sortedByDescending { it.notification.`when` }.forEach { style.addLine(it.notification.extras.getString(EXTRA_TITLE).orEmpty()) }
        val newest = kids.maxOf { it.notification.`when` }
        val title = NotifyText.summaryTitle(kids.size)
        manager.notify(
            summaryId(walletId),
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_received)
                .setContentTitle(title)
                .setSubText(walletName(walletId)?.let(NotifyText::walletLabel))
                .setStyle(style)
                .setContentIntent(tap(walletId, -1, summaryId(walletId)))
                .setGroup(groupOf(walletId))
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setWhen(newest)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion(NotifyText.PUBLIC_TITLE, newest))
                .build(),
        )
    }

    private fun children(group: String) = manager.activeNotifications.filter {
        it.notification.group == group && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
    }

    private fun publicVersion(title: String, whenMs: Long?) = Notification.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_received).setContentTitle(title).apply { whenMs?.let { setWhen(it) } }.build()

    private fun tap(walletId: Long, rowId: Long, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN)
            .putExtra(EXTRA_WALLET, walletId)
            .putExtra(EXTRA_ROW, rowId)
            .putExtra(EXTRA_ID, requestCode)
            .putExtra(EXTRA_TOKEN, NotifyPrefs.tapToken(context))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun ensureChannel() {
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT))
    }

    data class Tap(val walletId: Long, val rowId: Long, val notificationId: Int)

    companion object {
        const val CHANNEL = "received"
        const val CHANNEL_NAME = "Received"
        const val ACTION_OPEN = "app.flickwallet.OPEN_TX"
        const val EXTRA_WALLET = "notify_wallet"
        const val EXTRA_ROW = "notify_row"
        const val EXTRA_ID = "notify_id"
        const val EXTRA_TOKEN = "notify_token"
        private const val EXTRA_TITLE = "notify_title"
        const val DEBOUNCE_MS = 1_500L

        fun idOf(i: Incoming): Int = ("tx:" + i.walletId + ":" + i.key).hashCode()
        fun summaryId(walletId: Long): Int = ("group:$walletId").hashCode()
        fun groupOf(walletId: Long) = "flick.tx.$walletId"

        fun tapOf(intent: Intent?, context: Context): Tap? {
            if (intent?.action != ACTION_OPEN) return null
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            if (intent.getStringExtra(EXTRA_TOKEN) != NotifyPrefs.tapToken(context)) return null
            val w = intent.getLongExtra(EXTRA_WALLET, -1).takeIf { it >= 0 } ?: return null
            return Tap(w, intent.getLongExtra(EXTRA_ROW, -1), intent.getIntExtra(EXTRA_ID, 0))
        }

        fun processInFront(): Boolean {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }
    }
}
