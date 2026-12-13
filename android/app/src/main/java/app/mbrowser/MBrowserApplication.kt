package app.mbrowser

import android.app.Application
import app.mbrowser.engine.DataBackupEngine
import app.mbrowser.rust.RustBridge

/**
 * Application entry point handling single-pass pending restore promotion
 * and background native library warmup before [MainActivity] composition.
 */
class MBrowserApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DataBackupEngine.applyPendingRestoreIfPresent(applicationContext)
        Thread(
            { runCatching { RustBridge.isNativeLoaded } },
            "mbrowser-rust-warmup",
        ).apply {
            isDaemon = true
            start()
        }
    }
}
