package app.flickwallet.auth

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

object Auth {
    fun deviceSecure(activity: Activity): Boolean = activity.getSystemService(KeyguardManager::class.java).isDeviceSecure

    sealed interface Result {
        data class Ok(val cipher: Cipher?) : Result
        data object Cancelled : Result
        data class Failed(val message: String) : Result
    }

    suspend fun prompt(activity: Activity, title: String, subtitle: String? = null, cipher: Cipher? = null): Result =
        suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            val prompt = BiometricPrompt.Builder(activity)
                .setTitle(title)
                .apply { if (subtitle != null) setSubtitle(subtitle) }
                .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
                .build()
            val callback = object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (cont.isActive) cont.resume(Result.Ok(result.cryptoObject?.cipher))
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (!cont.isActive) return
                    val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                    cont.resume(if (cancelled) Result.Cancelled else Result.Failed(errString.toString()))
                }
            }
            try {
                if (cipher != null) {
                    prompt.authenticate(BiometricPrompt.CryptoObject(cipher), signal, activity.mainExecutor, callback)
                } else {
                    prompt.authenticate(signal, activity.mainExecutor, callback)
                }
            } catch (_: RuntimeException) {
                if (cont.isActive) cont.resume(Result.Failed("Authentication is not available"))
            }
        }
}
