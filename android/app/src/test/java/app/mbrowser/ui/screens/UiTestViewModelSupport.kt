package app.mbrowser.ui.screens

import android.app.Application
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.viewmodel.MBrowserViewModel
import org.robolectric.shadows.ShadowLooper

internal fun ComposeContentTestRule.advanceStep(update: () -> Unit) {
    runOnIdle(update)
    mainClock.advanceTimeByFrame()
    waitForIdle()
    mainClock.advanceTimeBy(600)
    ShadowLooper.idleMainLooper()
    waitForIdle()
}

internal inline fun withReadyTestViewModel(block: (Application, MBrowserViewModel) -> Unit) {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val store = ViewModelStore()
    try {
        val vm = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory.getInstance(app),
        )[MBrowserViewModel::class.java]
        val deadline = System.currentTimeMillis() + 15_000L
        while (!vm.ready.value && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20L)
        }
        check(vm.ready.value) { "MBrowserViewModel did not become ready (phase=${vm.startupPhase.value})" }
        block(app, vm)
    } finally {
        store.clear()
    }
}
