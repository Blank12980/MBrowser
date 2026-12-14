package app.mbrowser

import android.app.Application
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.engine.DataBackupEngine
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.setRustUiLanguage

/**
 * Application entry point handling single-pass pending restore promotion,
 * locale initialization, and background native library warmup before [MainActivity] composition.
 */
class MBrowserApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLocaleManager.init(applicationContext)
        AppLocaleManager.registerLanguageChangedHook { setRustUiLanguage(it) }
        DataBackupEngine.applyPendingRestoreIfPresent(applicationContext)
        Thread(
            {
                runCatching { sweepStalePdfTempFiles() }
                runCatching { RustBridge.isNativeLoaded }
            },
            "mbrowser-rust-warmup",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun sweepStalePdfTempFiles() {
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.startsWith("pdf_dec_") || file.name.startsWith("pdf_src_"))) {
                file.delete()
            }
        }
    }
}
