package app.flickwallet.model

import app.flickwallet.R
import android.app.Activity
import android.app.ActivityManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import java.io.File
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import app.flickwallet.FlickApp
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.FingerprintWrap
import app.flickwallet.core.security.KeyVault
import app.flickwallet.core.security.KeystoreDeviceKey
import app.flickwallet.core.security.KeystoreFingerprintKey
import app.flickwallet.core.security.KeystoreWindowKey
import app.flickwallet.core.security.LimiterClock
import app.flickwallet.core.security.PinParams
import app.flickwallet.core.security.PinVault
import app.flickwallet.core.security.V1Store
import app.flickwallet.core.security.VaultException
import app.flickwallet.core.security.VaultKey
import app.flickwallet.core.security.VaultMigration
import app.flickwallet.core.security.WindowWrap

import app.flickwallet.core.security.PinLimiter
enum class PadKind {
    UNLOCK,

    ACTION,

    SEND,

    CHECK,

    OLD_PIN,
}

class PadRequest(val kind: PadKind, val title: String, val line: String? = null, val bar: String? = null, val pinOnly: Boolean = false, val send: SendText.Target? = null) {
    internal val result = CompletableDeferred<VaultKey?>()

    @Volatile var oldVault: String? = null

    @Volatile var byFingerprint: Boolean = false

    @Volatile var byReset: Boolean = false

    internal suspend fun awaitKey(): VaultKey? {
        var answered = false
        try {
            return result.await().also { answered = true }
        } finally {
            if (!answered) abandon()
        }
    }

    internal fun abandon() {
        if (!result.completeExceptionally(CancellationException("the pad's waiter left"))) {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            runCatching { result.getCompleted() }.getOrNull()?.close()
        }
    }
}

internal class AndroidLimiterClock(private val app: android.content.Context) : LimiterClock {
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Int = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)
}

internal class KeyGate(private val app: FlickApp, private val accounts: AccountSession, private val auth: AuthGate) {
    private val dir: File get() = accounts.noBackupDir
    internal val deviceKey by lazy { KeystoreDeviceKey() }
    internal val vault: PinVault by lazy { PinVault(dir, deviceKey, AndroidLimiterClock(app)) }
    internal val fingerprint: FingerprintWrap by lazy { FingerprintWrap(dir, KeystoreFingerprintKey()) }
    internal val window: WindowWrap by lazy { WindowWrap(dir, KeystoreWindowKey()) }

    internal val v1: V1Store = object : V1Store {
        override fun ids(): List<Long> = KeyVault.v1Ids(dir)

        override fun delete(id: Long) {
            KeyVault.fileFor(dir, id).delete()
            runCatching {
                val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                KeyVault.aliasFor(id).let { if (ks.containsAlias(it)) ks.deleteEntry(it) }
            }
        }
    }

    internal fun v1Vault(id: Long): KeyVault = DebugEndpoints.vault(dir, id) ?: KeyVault(dir, { true }, id)

    internal val migration by lazy { VaultMigration(vault, v1) }

    private val _pad = MutableStateFlow<PadRequest?>(null)

    @Volatile var beforePad: () -> Unit = {}

    val pad: StateFlow<PadRequest?> = _pad

    val wrongTries = MutableStateFlow<Int?>(null)

    @Volatile internal var offerAfterPin = false

    fun vaultIdOf(accountId: Long): Long = accounts.vaultIds[accountId] ?: accountId

    fun hasPin(): Boolean = vault.hasPin()

    fun needsPhrase(accountId: Long): Boolean {
        testAbsorb()
        if (watchOnly(accountId)) return false
        return vault.seedStatus(vaultIdOf(accountId)) != PinVault.SeedStatus.CURRENT
    }

    fun stranded(accountId: Long): Boolean = testAbsorb().let { !watchOnly(accountId) && vault.seedStatus(vaultIdOf(accountId)) == PinVault.SeedStatus.OLD }

    fun watchOnly(accountId: Long): Boolean = accounts._walletList.value.any { it.id == accountId && it.watch }

    fun openSeed(key: VaultKey, accountId: Long): WalletSecret = vault.openSeed(key, vaultIdOf(accountId))

    suspend fun unlock(title: String, line: String? = null, kind: PadKind = PadKind.ACTION, bar: String? = null, send: SendText.Target? = null): VaultKey? =
        request(PadRequest(kind, title, line, bar, send = send))

    suspend fun unlockByPin(title: String): VaultKey? = request(PadRequest(PadKind.ACTION, title, pinOnly = true))

    internal suspend fun noAuthKey(): VaultKey? {
        auth.promptsAsked.incrementAndGet()
        return testKey()
    }

    suspend fun request(req: PadRequest): VaultKey? {
        auth.promptsAsked.incrementAndGet()
        if (DebugEndpoints.noAuthVault && req.kind != PadKind.OLD_PIN) return testKey()
        var answered = false
        return try {
            withContext(Dispatchers.Main.immediate) {
                beforePad()
                _pad.value = req
            }
            req.awaitKey().also { answered = true }
        } finally {
            if (_pad.value === req) _pad.value = null
            if (!answered) req.abandon()
        }
    }

    suspend fun openSecret(accountId: Long, title: String, line: String? = null, kind: PadKind = PadKind.ACTION, bar: String? = null): WalletSecret? {
        if (watchOnly(accountId)) return null
        if (withContext(Dispatchers.IO) { needsPhrase(accountId) }) throw VaultException.KeyInvalidated(null)
        val key = unlock(title, line, kind, bar) ?: return null
        return key.use { k -> withOwned(WalletSecret::close) { openSeed(k, accountId) } }
    }

    fun finish(req: PadRequest, key: VaultKey?) {
        if (key != null && req.pinOnly && req.byFingerprint) {
            key.close()
            return
        }
        if (!req.result.complete(key)) key?.close()
    }

    @Volatile internal var afterTryForTest: (suspend (PinVault.PinTry) -> Unit)? = null

    suspend fun tryPin(pin: ByteArray): PinVault.PinTry = withOwned({ (it as? PinVault.PinTry.Ok)?.key?.close() }) {
        val r = vault.tryPin(pin)
        afterTryForTest?.invoke(r)
        if (r is PinVault.PinTry.Ok) afterCorrectPin(r.key, r.wrongBefore)
        r
    }

    suspend fun tryOldPin(pin: ByteArray): PinVault.OldPinTry =
        withOwned({ (it as? PinVault.OldPinTry.Ok)?.key?.close() }) { vault.tryOldPin(pin) }

    private fun afterCorrectPin(key: VaultKey, wrongBefore: Int) {
        val now = System.currentTimeMillis()
        runCatching { migration.cleanup(key) }
        pinCheck = pinCheck.afterCorrectPin(now)
        if (wrongBefore >= 3) wrongTries.value = wrongBefore
    }

    fun biometricReady(): Boolean =
        app.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    @Volatile private var fpAlive: Boolean? = null

    private fun fingerprintAlive(): Boolean = fpAlive ?: fingerprint.alive.also { fpAlive = it }

    fun loadState() {
        fpAlive = fingerprint.alive
    }

    fun fingerprintUsable(): Boolean = fingerprintAlive() && biometricReady()

    fun fingerprintFor(req: PadRequest): Boolean =
        !req.pinOnly && req.kind != PadKind.CHECK && req.kind != PadKind.OLD_PIN && fingerprintUsable()

    fun biometricLabel(): String =
        runCatching { app.getSystemService(BiometricManager::class.java)?.getStrings(BiometricManager.Authenticators.BIOMETRIC_STRONG)?.buttonLabel?.toString() }.getOrNull() ?: AppText(R.string.pin_fingerprint)

    suspend fun fingerprintKey(activity: Activity, req: PadRequest, title: String, negative: String, subtitle: String? = null): VaultKey? {
        if (req.pinOnly || req.kind == PadKind.CHECK || req.kind == PadKind.OLD_PIN) return null
        val cipher = withContext(Dispatchers.IO) { fingerprint.decryptCipher() }
        if (cipher == null) {
            fpAlive = false
            offerAfterPin = true
            return null
        }
        val ok = biometricSheet(activity, title, negative, cipher, BiometricManager.Authenticators.BIOMETRIC_STRONG, subtitle) ?: return null
        return withOwned({ it?.close() }) { runCatching { fingerprint.open(ok) }.getOrNull() }
    }

    suspend fun offerFingerprint(activity: Activity, key: VaultKey): Boolean {
        if (!biometricReady()) return false
        val cipher = withContext(Dispatchers.IO) { runCatching { fingerprint.encryptCipher() }.getOrNull() } ?: return false
        val ok = biometricSheet(activity, AppText(R.string.fingerprint_offer_title), AppText(R.string.fingerprint_offer_not_now), cipher, BiometricManager.Authenticators.BIOMETRIC_STRONG) ?: return false
        return withContext(Dispatchers.IO) { runCatching { fingerprint.seal(ok, key) }.isSuccess }.also { if (it) fpAlive = true }
    }

    private val _offerKey = MutableStateFlow<VaultKey?>(null)
    val offerPending: StateFlow<VaultKey?> = _offerKey

    fun offerOnHome(key: VaultKey) {
        _offerKey.getAndUpdate { key }?.close()
    }

    fun dropPendingOffer() {
        _offerKey.getAndUpdate { null }?.close()
    }

    suspend fun runPendingOffer(activity: Activity) {
        val key = _offerKey.getAndUpdate { null } ?: return
        try {
            offerFingerprint(activity, key)
        } finally {
            key.close()
        }
    }

    suspend fun turnFingerprintOff() = withContext(Dispatchers.IO) {
        fingerprint.delete()
        fpAlive = false
    }

    private suspend fun biometricSheet(activity: Activity, title: String, negative: String, cipher: Cipher, authenticators: Int, subtitle: String? = null): Cipher? =
        auth.counted {
            suspendCancellableCoroutine { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                val b = BiometricPrompt.Builder(activity).setTitle(title).setAllowedAuthenticators(authenticators)
                if (subtitle != null) b.setSubtitle(subtitle)
                if (authenticators and BiometricManager.Authenticators.DEVICE_CREDENTIAL == 0) {
                    b.setNegativeButton(negative, activity.mainExecutor) { _, _ -> if (cont.isActive) cont.resume(null) }
                }
                val callback = object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (cont.isActive) cont.resume(result.cryptoObject?.cipher)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
                try {
                    b.build().authenticate(BiometricPrompt.CryptoObject(cipher), signal, activity.mainExecutor, callback)
                } catch (e: RuntimeException) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }

    fun dropWindow() {
        runCatching { window.delete() }
    }

    suspend fun resetWithPhrase(pin: ByteArray, secret: WalletSecret, vaults: List<Long>): VaultKey = withOwned(VaultKey::close) {
        vault.resetWithPhrase(pin, params(), secret, vaults).also {
            fingerprint.delete()
            fpAlive = false
            window.delete()
            vaults.forEach { id -> runCatching { v1.delete(id) } }
            pinCheck = pinCheck.afterCorrectPin(System.currentTimeMillis())
        }
    }

    suspend fun setPin(pin: ByteArray, key: VaultKey) = withContext(Dispatchers.IO) {
        try {
            vault.setPin(pin, key, params())
        } catch (_: PinVault.PinIsCurrent) {
        }
        pinCheck = pinCheck.afterCorrectPin(System.currentTimeMillis())
    }

    fun params(): PinParams {
        val am = app.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val low = am?.isLowRamDevice == true || mem.totalMem in 1 until LOW_RAM_BYTES
        val base = if (low) PinParams.LOW_MEMORY else PinParams.NORMAL
        deviceKey.ensure()
        return base.copy(chain = if (DebugEndpoints.noAuthVault) 1 else deviceKey.calibrate(CHAIN_BUDGET_MS))
    }

    private val prefs get() = app.getSharedPreferences(FlickApp.PREFS, android.content.Context.MODE_PRIVATE)

    internal var pinCheck: PinCheckState
        get() = PinCheckState.decode(prefs.getString(PREF_CHECK, null)) ?: PinCheckState(System.currentTimeMillis())
        set(v) {
            prefs.edit { putString(PREF_CHECK, v.encode()) }
        }

    val fingerprintOn: Boolean get() = fingerprintAlive()

    fun checkDue(appLockOff: Boolean): Boolean =
        PinCheckState.shows(pinCheck, System.currentTimeMillis(), byFingerprint = true, fingerprintOn = fingerprintAlive(), appLockOff = appLockOff, waiting = vault.limiter.gate() != PinLimiter.Gate.Open)

    fun checkDone() {
        pinCheck = pinCheck.afterCheck(System.currentTimeMillis())
    }

    fun setChecksOn(on: Boolean) {
        pinCheck = pinCheck.copy(on = on)
    }

    fun destroyAll() {
        runCatching { vault.destroyAll() }
        runCatching { fingerprint.delete() }
        fpAlive = false
        runCatching { window.delete() }
        runCatching { deviceKey.delete() }
        prefs.edit { remove(PREF_CHECK) }
    }

    private suspend fun testKey(): VaultKey? = withOwned({ it?.close() }) {
        testAbsorb()
        (vault.tryPin(TEST_PIN.toByteArray()) as? PinVault.PinTry.Ok)?.key
    }

    @Synchronized
    private fun testAbsorb() {
        if (!DebugEndpoints.noAuthVault) return
        val ids = KeyVault.v1Ids(dir).filter { vault.seedStatus(it) != PinVault.SeedStatus.CURRENT }
        if (ids.isEmpty()) return
        val opened = ids.mapNotNull { id -> runCatching { v1Vault(id).let { v -> id to v.open(v.decryptCipher()) } }.getOrNull() }.toMap()
        try {
            val key = if (vault.hasPin()) (vault.tryPin(TEST_PIN.toByteArray()) as? PinVault.PinTry.Ok)?.key ?: return else VaultKey.generate()
            key.use { k ->
                opened.forEach { (id, sec) -> vault.sealSeed(k, id, sec) }
                if (!vault.hasPin()) vault.setPin(TEST_PIN.toByteArray(), k, params())
            }
        } finally {
            opened.values.forEach { it.close() }
        }
    }

    companion object {
        const val TEST_PIN = "481620"
        private const val PREF_CHECK = "pin_check"
        private const val LOW_RAM_BYTES = 3L * 1024 * 1024 * 1024
        private const val CHAIN_BUDGET_MS = 100L
    }
}
