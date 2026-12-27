package app.mbrowser.engine

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import app.mbrowser.R
import java.util.concurrent.atomic.AtomicLong

enum class BiometricAvailability {
    AVAILABLE,
    TEMPORARILY_UNAVAILABLE,
    UNAVAILABLE_NO_ENROLLMENT,
}

/**
 * Platform biometric & device-credential lock helper using framework APIs (zero extra deps).
 */
object BiometricLockController {
    private val promptGeneration = AtomicLong(0L)

    @Volatile
    private var activeCancellationSignal: CancellationSignal? = null

    fun cancelActivePrompt() {
        promptGeneration.incrementAndGet()
        val signal = activeCancellationSignal
        activeCancellationSignal = null
        runCatching { signal?.cancel() }
    }
    fun availability(context: Context): BiometricAvailability = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> availabilityApi30(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> availabilityApi29(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> availabilityApi28(context)
        else -> BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT
    }

    fun canAuthenticate(context: Context): Boolean = availability(context) == BiometricAvailability.AVAILABLE

    @RequiresApi(Build.VERSION_CODES.R)
    private fun availabilityApi30(context: Context): BiometricAvailability {
        val manager = context.getSystemService(BiometricManager::class.java)
            ?: return BiometricAvailability.TEMPORARILY_UNAVAILABLE
        val allowed = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val deviceSecure = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        return when (manager.canAuthenticate(allowed)) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            -> if (deviceSecure) BiometricAvailability.TEMPORARILY_UNAVAILABLE else BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT
            else -> BiometricAvailability.TEMPORARILY_UNAVAILABLE
        }
    }

    @Suppress("DEPRECATION") // Needed on API 29 for KeyguardManager/BiometricManager compat.
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun availabilityApi29(context: Context): BiometricAvailability {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val hasDeviceLock = keyguard?.isDeviceSecure == true
        val manager = context.getSystemService(BiometricManager::class.java)
        val bioStatus = manager?.canAuthenticate() ?: BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE
        return when {
            hasDeviceLock || bioStatus == BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.AVAILABLE
            keyguard != null && (
                bioStatus == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ||
                    bioStatus == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
                ) -> BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT
            else -> BiometricAvailability.TEMPORARILY_UNAVAILABLE
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun availabilityApi28(context: Context): BiometricAvailability {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
            ?: return BiometricAvailability.TEMPORARILY_UNAVAILABLE
        if (!keyguard.isDeviceSecure) return BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT
        val fm = context.getSystemService("fingerprint")
            ?: return BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT
        val hasEnrolled = runCatching {
            val hw = fm.javaClass.getMethod("isHardwareDetected").invoke(fm) as? Boolean ?: false
            val enrolled = fm.javaClass.getMethod("hasEnrolledFingerprints").invoke(fm) as? Boolean ?: false
            hw && enrolled
        }.getOrDefault(false)
        return if (hasEnrolled) {
            BiometricAvailability.AVAILABLE
        } else {
            BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT
        }
    }

    fun authenticate(
        activity: Activity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onError(
                appStr(
                    R.string.biometric_requires_android_9,
                    "Biometric lock requires Android 9 or later",
                ),
            )
            return
        }
        authenticateApi28(activity, title, subtitle, onSuccess, onError)
    }

    @Suppress("DEPRECATION") // Needed on API 29 for device-credential fallback.
    @RequiresApi(Build.VERSION_CODES.P)
    private fun authenticateApi28(
        activity: Activity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val allowed = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            builder.setAllowedAuthenticators(allowed)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setDeviceCredentialAllowed(true)
        } else {
            builder.setNegativeButton(appStr(R.string.common_cancel, "Cancel"), executor) { _, _ ->
                onError(appStr(R.string.biometric_cancelled, "Verification cancelled"))
            }
        }
        cancelActivePrompt()
        val gen = promptGeneration.incrementAndGet()
        val signal = CancellationSignal()
        activeCancellationSignal = signal
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                if (activeCancellationSignal === signal) activeCancellationSignal = null
                if (promptGeneration.get() == gen) onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                if (activeCancellationSignal === signal) activeCancellationSignal = null
                if (promptGeneration.get() != gen) return
                onError(
                    errString?.toString()?.takeIf { it.isNotBlank() }
                        ?: appStr(R.string.biometric_verify_failed, "Could not verify identity"),
                )
            }

            override fun onAuthenticationFailed() {
                // System prompt handles retries; keep user inside gate.
            }
        }
        runCatching {
            builder.build().authenticate(signal, executor, callback)
        }.onFailure { err ->
            if (activeCancellationSignal === signal) activeCancellationSignal = null
            if (promptGeneration.get() == gen) {
                onError(err.message ?: appStr(R.string.biometric_unavailable, "Biometrics unavailable"))
            }
        }
    }
}
