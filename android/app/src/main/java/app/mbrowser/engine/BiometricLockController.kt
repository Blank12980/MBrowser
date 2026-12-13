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

/**
 * Platform biometric & device-credential lock helper using framework APIs (zero extra deps).
 */
object BiometricLockController {
    fun canAuthenticate(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
            val manager = context.getSystemService(BiometricManager::class.java)
            val allowed = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            manager?.canAuthenticate(allowed) == BiometricManager.BIOMETRIC_SUCCESS
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
            canAuthenticateApi29(context)
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
            context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        }
        else -> false
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun canAuthenticateApi29(context: Context): Boolean {
        val manager = context.getSystemService(BiometricManager::class.java) ?: return false
        return manager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS ||
            context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
    }

    fun authenticate(
        activity: Activity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onError("Биометрическая блокировка требует Android 9 или выше")
            return
        }
        authenticateApi28(activity, title, subtitle, onSuccess, onError)
    }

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
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            builder.setAllowedAuthenticators(allowed)
        } else {
            builder.setNegativeButton("Отмена", executor) { _, _ ->
                onError("Проверка отменена")
            }
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                onError(errString?.toString()?.takeIf { it.isNotBlank() } ?: "Не удалось подтвердить личность")
            }

            override fun onAuthenticationFailed() {
                // System prompt handles retries; keep user inside gate.
            }
        }
        runCatching {
            builder.build().authenticate(CancellationSignal(), executor, callback)
        }.onFailure { err ->
            onError(err.message ?: "Биометрия недоступна")
        }
    }
}
