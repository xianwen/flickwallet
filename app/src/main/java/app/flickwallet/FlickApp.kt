package app.flickwallet

import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.live.CheckedStore
import android.app.Activity
import app.flickwallet.data.store.Store
import android.content.Context
import android.os.Bundle
import android.os.StrictMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import app.flickwallet.due.DueHost
import app.flickwallet.due.DueWork
import app.flickwallet.data.live.PendingJobs
import app.flickwallet.data.snapshot.SnapshotFile
import app.flickwallet.data.snapshot.UiSnapshot
import app.flickwallet.model.AppModel
import app.flickwallet.model.LockTimeout

import app.flickwallet.core.security.KeyVault
import app.flickwallet.model.ActiveWallet
import app.flickwallet.model.ChainReady
class Startup(
    val snapshot: UiSnapshot?,
    val hasWallet: Boolean,
    val lockTimeout: LockTimeout,
    val keysPending: Boolean = true,
) {
    companion object {
        const val GEN = 0L
    }
}

class FlickApp : Store.Launch.Root(), DueHost {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var _model: AppModel? = null
    val model: AppModel get() = Start.current(this)

    val uiMemos = app.flickwallet.screens.UiMemos()

    fun republishNames() {
        _model?.republishNames()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        republishNames()
    }

    internal class Start private constructor(val app: FlickApp) {
        val database = lazy { app.startStore() }

        companion object {
            fun current(app: FlickApp): AppModel = app._model ?: synchronized(app) {
                app._model ?: AppModel.start(Start(app)).also { app._model = it }
            }
        }
    }

    fun resetModelForTest(wipe: Boolean = false, keepPrefs: Boolean = false) {
        synchronized(this) {
            startupThread.join()
            _model?.let { m ->
                val w = m.stopWork()
                try { awaitStoppedForTest(w, 5_000) } finally {
                    m.close()
                    _model = null
                }
            }
            _model = null
            if (wipe) {
                resetStepHook?.invoke("wiping")
                wipeForTest(keepPrefs)
            }
            startup = null
            startupThread = Thread({
                resetStepHook?.invoke("reading")
                val dir = noBackupFilesDir
                val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val active = ActiveWallet.read(prefs)
                startup = Startup(
                    snapshot = SnapshotFile(dir, active).read(),
                hasWallet = app.flickwallet.core.security.SecretWipe.hasStored(dir, active),
                    lockTimeout = LockTimeout.read(prefs),
                    keysPending = ChainReady.pending(prefs) ||
                        !prefs.getBoolean(AppModel.VAULT_ROWS_CHECKED, false),
                )
            }, "flick-startup-test").apply { start() }
            startupThread.join()
        }
    }

    @Volatile internal var resetStepHook: ((String) -> Unit)? = null

    private fun wipeForTest(keepPrefs: Boolean) {
        deleteDatabase("flick.db")
        check(!getDatabasePath("flick.db").exists()) { "the database is still there after the wipe" }
        noBackupFilesDir.listFiles()?.forEach { it.deleteRecursively() }
        check(noBackupFilesDir.listFiles().isNullOrEmpty()) { "no_backup still holds ${noBackupFilesDir.listFiles()?.size} entries after the wipe" }
        if (!keepPrefs) check(getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()) { "the preferences were not cleared" }
    }

    private fun awaitStoppedForTest(job: kotlinx.coroutines.Job, timeoutMs: Long) {
        val idle = if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) robolectricIdleMain else null
        if (idle == null) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return
            kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { job.join() } }
            return
        }
        val end = Clock.System.monoNs() + timeoutMs * 1_000_000
        var rounds = timeoutMs / 5
        while (!job.isCompleted && Clock.System.monoNs() < end && rounds-- > 0) {
            idle()
            if (!job.isCompleted) Thread.sleep(5)
        }
    }

    private val robolectricIdleMain: (() -> Unit)? by lazy {
        runCatching { Class.forName("org.robolectric.shadows.ShadowLooper").getMethod("idleMainLooper") }
            .getOrNull()?.let { m -> { m.invoke(null); Unit } }
    }

    @Volatile private var startup: Startup? = null
    private lateinit var startupThread: Thread

    private var started = 0

    override fun onCreate() {
        super.onCreate()
        app.flickwallet.model.AppText.install(this)
        app.flickwallet.model.GeneratedNames.install(this)
        if (BuildConfig.DEBUG) {
            val policy = StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog()
            StrictMode.setThreadPolicy((if (strictModeDies()) policy.penaltyDeath() else policy).build())
            StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedSqlLiteObjects().penaltyLog().build())
        }
        app.flickwallet.diag.Diagnostics.install(this)
        startupThread = Thread({
            val dir = noBackupFilesDir
            val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val active = ActiveWallet.read(prefs)
            startup = Startup(
                snapshot = SnapshotFile(dir, active).read(),
                hasWallet = app.flickwallet.core.security.SecretWipe.hasStored(dir, active),
                lockTimeout = LockTimeout.read(prefs),
                    keysPending = ChainReady.pending(prefs) ||
                        !prefs.getBoolean(AppModel.VAULT_ROWS_CHECKED, false),
            )
        }, "flick-startup").apply { start() }
        checkedThread = Thread({ checkedTimes = readCheckedTimes() }, "flick-checked").apply { start() }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (started++ == 0) model.onForeground()
            }

            override fun onActivityStopped(activity: Activity) {
                if (--started == 0 && !activity.isChangingConfigurations) model.onBackground()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun readCheckedTimes(): CheckedStore.Startup? = runCatching {
        val f = getDatabasePath(Store.NAME)
        if (!f.exists()) return@runCatching CheckedStore.Startup.empty()
        android.database.sqlite.SQLiteDatabase.openDatabase(f.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
            CheckedStore.Startup.fromStore(db)
        }
    }.getOrNull()

    private lateinit var checkedThread: Thread
    @Volatile private var checkedTimes: CheckedStore.Startup? = null

    fun checkedTimesIfDone(): CheckedStore.Startup? = if (checkedThread.isAlive) null else checkedTimes

    fun checkedTimesBlocking(): CheckedStore.Startup? {
        checkedThread.join()
        return checkedTimes
    }

    fun startup(maxMs: Long = 50): Startup? {
        startup?.let { return it }
        val old = StrictMode.allowThreadDiskReads()
        try {
            startupThread.join(maxMs)
        } finally {
            StrictMode.setThreadPolicy(old)
        }
        return startup
    }

    fun startupBlocking(): Startup {
        startupThread.join()
        return startup!!
    }

    override val dueWork: DueWork = object : DueWork {
        override suspend fun runPendingCheck(): Boolean = model.pendingCheck()
        override suspend fun runSyncRound() {
            if (app.flickwallet.data.diag.Diag.on) app.flickwallet.data.diag.Diag.trace("job wake kind=sync")
            try {
                model.syncRound()
                if (app.flickwallet.data.diag.Diag.on) app.flickwallet.data.diag.Diag.trace("job end kind=sync result=ok")
            } catch (e: Throwable) {
                if (app.flickwallet.data.diag.Diag.on) app.flickwallet.data.diag.Diag.trace("job end kind=sync result=${e.javaClass.simpleName}")
                throw e
            }
        }
        override suspend fun runHistoryStep(maxMs: Long): Boolean = model.historyStep(maxMs, fromJob = true)
    }

    fun cancelPendingJobs() = scope.launch { PendingJobs.cancel(this@FlickApp) }

    companion object {
        fun strictModeDies(flickCi: String? = System.getProperty("flick.ci")): Boolean = flickCi != "1" && flickCi != "true"

        const val PREFS = "flick"
    }
}
