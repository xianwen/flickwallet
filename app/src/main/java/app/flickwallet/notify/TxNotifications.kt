package app.flickwallet.notify

import app.flickwallet.data.diag.Diag
import android.Manifest
import android.app.Notification
import app.flickwallet.model.TransactionStatusText
import app.flickwallet.core.ChainKind
import app.flickwallet.data.store.TxStatus
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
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
import app.flickwallet.data.notify.Gone
import app.flickwallet.data.notify.Incoming
import app.flickwallet.data.notify.Settled
import app.flickwallet.data.notify.IncomingNotices
import app.flickwallet.data.store.Store
import app.flickwallet.core.NoticeRules

object NotifyPrefs {
    const val ENABLED = "notifications_enabled"
    const val PROMPTED = "notif_prompted"
    const val SYSTEM_ASKED = "notif_system_asked"
    const val PROMPT_PENDING = "notif_prompt_pending"

    fun promptDue(c: Context): Boolean {
        val p = prefs(c)
        return Build.VERSION.SDK_INT >= 33 && enabled(c) && !p.getBoolean(PROMPTED, false) && p.getBoolean(PROMPT_PENDING, false) && !systemAllowed(c)
    }

    fun markPrompted(c: Context) = prefs(c).edit { putBoolean(PROMPTED, true); putBoolean(PROMPT_PENDING, false) }

    fun enabled(c: Context) = prefs(c).getBoolean(ENABLED, true)

    fun systemAllowed(c: Context): Boolean =
        c.getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    fun allowed(c: Context) = enabled(c) && systemAllowed(c)

    fun androidSettings(c: Context): Intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @androidx.annotation.WorkerThread
    fun tapToken(c: Context): String {
        val p = prefs(c)
        p.getString(TAP_TOKEN, null)?.let { return it }
        val t = java.util.UUID.randomUUID().toString()
        p.edit { putString(TAP_TOKEN, t) }
        return t
    }

    private const val TAP_TOKEN = "notify_tap_token"

    fun prefs(c: Context) = c.applicationContext.getSharedPreferences("flick", Context.MODE_PRIVATE)
}

class TxNotifier(
    private val context: Context,
    private val store: () -> Store,
    private val walletName: (Long) -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val screen: () -> NoticeRules.Screen = { NoticeRules.Screen.BACKGROUND },
    private val onConfirmed: (count: Int) -> Unit = {},
    private val progressHead: (ChainKind) -> Long? = { null },
) {
    private val notices by lazy { IncomingNotices(store(), visibleProgress = ::visibleProgress, clock = now) }
    private val lock = Mutex()

    val promptChanges = kotlinx.coroutines.flow.MutableStateFlow(0)
    private var watch: Job? = null
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @OptIn(FlowPreview::class)
    fun watch(scope: CoroutineScope) {
        if (watch?.isActive == true) return
        watch = scope.launch {
            store().transactionChanges().debounce(DEBOUNCE_MS).collect {
                try {
                    run()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (Diag.on) Diag.trace("notify pass result=error ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private class Owed(val posts: List<Incoming> = emptyList(), val confirmed: List<Incoming> = emptyList(), val gone: List<Gone> = emptyList()) {
        fun without(drop: (walletId: Long, id: Int) -> Boolean) = Owed(
            posts.filterNot { drop(it.walletId, idOf(it)) },
            confirmed.filterNot { drop(it.walletId, idOf(it)) },
            gone.filterNot { drop(it.walletId, idOf(it.walletId, it.key)) },
        )
    }
    private val owedLock = Any()
    private var owed = Owed()

    private val clears = ArrayList<(walletId: Long, id: Int) -> Boolean>()

    private fun takeOwed(): Owed = synchronized(owedLock) {
        clears.clear()
        owed.also { owed = Owed() }
    }

    private fun keepOwed(o: Owed) = synchronized(owedLock) { owed = clears.fold(o) { acc, drop -> acc.without(drop) } }

    private fun stillOwed(items: List<Incoming>): List<Incoming> = synchronized(owedLock) {
        items.filterNot { i -> clears.any { it(i.walletId, idOf(i)) } }
    }

    private fun dropOwed(drop: (walletId: Long, id: Int) -> Boolean) = synchronized(owedLock) {
        owed = owed.without(drop)
        clears += drop
    }

    private fun current(posts: List<Incoming>, s: Settled): List<Incoming> {
        if (posts.isEmpty()) return posts
        val gone = s.gone.mapTo(HashSet()) { idOf(it.walletId, it.key) }
        val confirmed = s.confirmed.associateBy { idOf(it) }
        return posts.filter { idOf(it) !in gone }.map { confirmed[idOf(it)] ?: it }
    }

    private fun traceDropped(what: String, items: List<Incoming>, why: String) {
        if (Diag.on) items.forEach { Diag.trace("notify $what ${labelOf(it)} result=dropped reason=$why") }
    }

    suspend fun run() = lock.withLock {
        val allowed = NotifyPrefs.allowed(context)
        val where = screen()
        val arrive = NoticeRules.route(NoticeRules.Event.ARRIVED, where, allowed)
        val confirm = NoticeRules.route(NoticeRules.Event.CONFIRMED, where, allowed)
        if (Diag.on) traceState(allowed)
        if (Diag.on) Diag.trace("notify pass screen=$where")
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            var arrivedUnasked = false
            val list = notices.take({ !allowed }) { if (!allowed) arrivedUnasked = true }
            val retry = takeOwed()
            val s = try {
                notices.settle()
            } catch (e: Exception) {
                if (Diag.on) Diag.trace("notify settle result=error ${e.javaClass.simpleName}")
                Settled()
            }
            val posting = arrive.system == NoticeRules.System.POST
            if (!allowed) traceDropped("post", retry.posts, "not_allowed")
            else if (!posting) traceDropped("post", retry.posts, "flick_open")
            val again = if (posting) stillOwed(current(retry.posts, s)) else emptyList()
            if (!posting && allowed) traceDropped("post", list, "flick_open")
            val posts = current(post(if (posting) list else emptyList(), again, arrivedUnasked), s)
            if (confirm.snack && s.confirmed.isNotEmpty()) {
                try {
                    onConfirmed(s.confirmed.size)
                } catch (e: Exception) {
                    if (Diag.on) Diag.trace("notify snack result=error ${e.javaClass.simpleName}")
                }
                if (Diag.on) Diag.trace("notify snack confirmed=${s.confirmed.size}")
            }
            keepOwed(Owed(posts, retry.confirmed, retry.gone))
            keepOwed(Owed(posts, confirmedInPlace(s.confirmed + s.progress, retry.confirmed), takeAway(s.gone, retry.gone)))
        }
    }

    private fun <T> each(
        what: String, fresh: List<T>, again: List<T>, label: (T) -> String, failed: MutableList<T> = ArrayList(), act: (T) -> Unit,
    ): List<T> {
        for (x in (again + fresh).distinct()) {
            try {
                act(x)
            } catch (e: Exception) {
                failed += x
                if (Diag.on) Diag.trace("notify $what ${label(x)} result=error ${e.javaClass.simpleName} next=${if (x in again) "dropped" else "retry"}")
            }
        }
        return failed.filter { it !in again }
    }

    private fun labelOf(i: Incoming) = "wallet=${i.walletId} tx=${Diag.short(i.hash)}"
    private fun labelOf(g: Gone) = "wallet=${g.walletId} tx=${Diag.short(g.key.substringAfter(':').substringBeforeLast(':'))}"

    private fun summaries(walletIds: List<Long>) = walletIds.distinct().forEach { id ->
        try {
            rebuildSummary(id)
        } catch (e: Exception) {
            if (Diag.on) Diag.trace("notify summary wallet=$id result=error ${e.javaClass.simpleName}")
        }
    }

    private fun confirmedInPlace(confirmed: List<Incoming>, again: List<Incoming>): List<Incoming> {
        if (confirmed.isEmpty() && again.isEmpty()) return emptyList()
        val showing = try {
            manager.activeNotifications.associate { it.id to it.notification.extras }
        } catch (e: Exception) {
            if (Diag.on) Diag.trace("notify confirm result=error ${e.javaClass.simpleName} next=retry")
            traceDropped("confirm", again, "retried")
            return confirmed
        }
        val updated = (confirmed + again).distinctBy { idOf(it) }.filter { row ->
            val extras = showing[idOf(row)] ?: return@filter false
            !extras.containsKey(EXTRA_PROGRESS_ROW) ||
                progress(row) != extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        }
        val failed = ArrayList<Incoming>()
        each("confirm", updated.filter { it !in again }, updated.filter { it in again }, { labelOf(it) }, failed) { manager.notify(idOf(it), child(it, alert = false)) }
        if (Diag.on) confirmed.forEach { Diag.trace("confirmed wallet=${it.walletId} tx=${Diag.short(it.hash)} updated=${idOf(it) in showing && it !in failed}") }
        summaries(updated.filter { it !in failed }.map { it.walletId })
        return failed.filter { it !in again }
    }

    private fun takeAway(gone: List<Gone>, again: List<Gone>): List<Gone> {
        val failed = ArrayList<Gone>()
        val left = each("cancel", gone, again, { labelOf(it) }, failed) { manager.cancel(idOf(it.walletId, it.key)) }
        val done = (again + gone).distinct().filter { it !in failed }
        if (Diag.on) done.forEach { Diag.trace("cancelled ${labelOf(it)} reason=dropped_replaced_or_failed") }
        summaries(done.map { it.walletId })
        return left
    }

    private fun post(list: List<Incoming>, again: List<Incoming>, arrivedUnasked: Boolean): List<Incoming> {
        if (arrivedUnasked && NotifyPrefs.enabled(context) && !NotifyPrefs.prefs(context).getBoolean(NotifyPrefs.PROMPTED, false)) {
            NotifyPrefs.prefs(context).edit { putBoolean(NotifyPrefs.PROMPT_PENDING, true) }
            promptChanges.value++
        }
        val all = (again + list).distinct()
        if (all.isEmpty()) return emptyList()
        try {
            ensureChannel()
        } catch (e: Exception) {
            if (Diag.on) Diag.trace("notify channel result=error ${e.javaClass.simpleName} next=retry")
            traceDropped("post", again, "retried")
            return list
        }
        val newest = all.maxBy { it.at }
        val failed = ArrayList<Incoming>()
        val left = each("post", list, again, { labelOf(it) }, failed) { manager.notify(idOf(it), child(it, alert = it === newest)) }
        val done = all.filter { it !in failed }
        if (Diag.on) done.forEach { Diag.trace("posted wallet=${it.walletId} asset=${it.asset} out=${it.out} tx=${Diag.short(it.hash)}:${it.logIndex} channel_importance=${manager.getNotificationChannel(CHANNEL)?.importance}") }
        summaries(done.map { it.walletId })
        return left
    }

    private fun traceState(allowed: Boolean) {
        val permission = if (android.os.Build.VERSION.SDK_INT < 33) "n/a"
        else (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED).toString()
        Diag.trace(
            "notifier state switch_on=${NotifyPrefs.enabled(context)} permission_granted=$permission app_enabled=${manager.areNotificationsEnabled()} " +
                "channel_importance=${manager.getNotificationChannel(CHANNEL)?.importance} allowed=$allowed",
        )
    }

    fun opened(walletId: Long, notificationId: Int) {
        dropOwed { _, id -> id == notificationId }
        manager.cancel(notificationId)
        rebuildSummary(walletId)
    }

    fun clearWallet(walletId: Long) {
        dropOwed { w, _ -> w == walletId }
        children(groupOf(walletId)).forEach { manager.cancel(it.id) }
        manager.cancel(summaryId(walletId))
    }

    fun clearAll() {
        dropOwed { _, _ -> true }
        manager.cancelAll()
    }

    private fun identity(walletId: Long): String? = NoticeRules.identity(walletName(walletId), concealed = false)
    private fun progress(i: Incoming) =
        TransactionStatusText.progress(i.asset.chain, i.status, i.block, progressHead(i.asset.chain))

    private fun visibleProgress(): Set<Long> = try {
        if (!NotifyPrefs.allowed(context)) emptySet() else manager.activeNotifications.mapNotNullTo(mutableSetOf()) {
            val extras = it.notification.extras
            if (extras.containsKey(EXTRA_PROGRESS_ROW)) extras.getLong(EXTRA_PROGRESS_ROW) else null
        }
    } catch (e: Exception) {
        if (Diag.on) Diag.trace("notify progress result=error ${e.javaClass.simpleName}")
        emptySet()
    }

    private fun child(i: Incoming, alert: Boolean): Notification {
        val name = identity(i.walletId)
        val title = NotifyText.title(i)
        val label = progress(i)
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_received)
            .setContentTitle(title)
            .setContentText(NotifyText.body(i, name, now(), ZoneId.systemDefault()))
            .setContentIntent(tap(i.walletId, i.rowId, idOf(i)))
            .setSubText(label)
            .setGroup(groupOf(i.walletId))
            .setGroupAlertBehavior(if (alert) Notification.GROUP_ALERT_CHILDREN else Notification.GROUP_ALERT_SUMMARY)
            .setOnlyAlertOnce(true)
            .apply { i.knownAt?.let { setWhen(it) } }
            .setShowWhen(i.knownAt != null)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(NotifyText.PUBLIC_TITLE, i.knownAt))
            .addExtras(android.os.Bundle().apply {
                putString(EXTRA_TITLE, NotifyText.line(i))
                putBoolean(EXTRA_OUT, i.out)
                if (i.status == TxStatus.CONFIRMED && label != null) putLong(EXTRA_PROGRESS_ROW, i.rowId)
            })
            .build()
    }

    private fun rebuildSummary(walletId: Long) {
        val kids = children(groupOf(walletId))
        if (kids.size < 2) {
            manager.cancel(summaryId(walletId))
            return
        }
        val style = Notification.InboxStyle()
        val anyOut = kids.any { it.notification.extras.getBoolean(EXTRA_OUT) }
        kids.sortedByDescending { it.notification.`when` }.forEach { k ->
            val e = k.notification.extras
            val amount = if (anyOut) e.getCharSequence(Notification.EXTRA_TITLE)?.toString() else e.getString(EXTRA_TITLE)
            style.addLine(listOfNotNull(amount, e.getCharSequence(Notification.EXTRA_SUB_TEXT)).joinToString(" · "))
        }
        val newest = kids.maxOf { it.notification.`when` }
        val title = NotifyText.summaryTitle(kids.size, anyOut)
        manager.notify(
            summaryId(walletId),
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_received)
                .setContentTitle(title)
                .setSubText(identity(walletId)?.let(NotifyText::walletLabel))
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
        val name = NotifyText.CHANNEL_NAME
        if (manager.getNotificationChannel(CHANNEL)?.name?.toString() == name) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_DEFAULT))
    }

    data class Tap(val walletId: Long, val rowId: Long, val notificationId: Int)

    companion object {
        const val CHANNEL = "received"
        const val ACTION_OPEN = "app.flickwallet.OPEN_TX"
        const val EXTRA_WALLET = "notify_wallet"
        const val EXTRA_ROW = "notify_row"
        const val EXTRA_ID = "notify_id"
        const val EXTRA_TOKEN = "notify_token"
        private const val EXTRA_PROGRESS_ROW = "notify_progress_row"
        private const val EXTRA_TITLE = "notify_title"
        private const val EXTRA_OUT = "notify_out"
        const val DEBOUNCE_MS = 1_500L

        fun idOf(i: Incoming): Int = idOf(i.walletId, i.key)
        fun idOf(walletId: Long, key: String): Int = ("tx:" + walletId + ":" + key).hashCode()
        fun summaryId(walletId: Long): Int = ("group:$walletId").hashCode()
        fun groupOf(walletId: Long) = "flick.tx.$walletId"

        @androidx.annotation.WorkerThread
        fun tapOf(intent: Intent?, context: Context): Tap? {
            if (intent?.action != ACTION_OPEN) return null
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            if (intent.getStringExtra(EXTRA_TOKEN) != NotifyPrefs.tapToken(context)) return null
            val w = intent.getLongExtra(EXTRA_WALLET, -1).takeIf { it >= 0 } ?: return null
            return Tap(w, intent.getLongExtra(EXTRA_ROW, -1), intent.getIntExtra(EXTRA_ID, 0))
        }
    }
}
