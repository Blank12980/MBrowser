package app.mbrowser.engine

import android.content.Context
import android.os.Build
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * Connects [GeckoSession.setAutofillDelegate] to Android's system [AutofillManager]
 * so third-party password managers (Bitwarden, KeePassDX, 1Password) work inside web forms.
 */
internal class GeckoAutofillBridge(
    context: Context,
    private val geckoViewProvider: () -> GeckoView?,
) {
    private val autofillManager: AutofillManager? =
        context.applicationContext.getSystemService(AutofillManager::class.java)

    val delegate: Autofill.Delegate = object : Autofill.Delegate {
        override fun onNodeFocus(
            session: GeckoSession,
            node: Autofill.Node,
            data: Autofill.NodeData,
        ) {
            if (session.settings.usePrivateMode) return
            val view = geckoViewProvider() ?: return
            if (view.session !== session) return
            val afm = autofillManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && afm.isEnabled) {
                runCatching { afm.notifyViewEntered(view, data.id, node.screenRect) }
            }
        }

        override fun onNodeBlur(
            session: GeckoSession,
            node: Autofill.Node,
            data: Autofill.NodeData,
        ) {
            if (session.settings.usePrivateMode) return
            val view = geckoViewProvider() ?: return
            if (view.session !== session) return
            autofillManager?.let { afm ->
                runCatching { afm.notifyViewExited(view, data.id) }
            }
        }

        override fun onNodeRemove(
            session: GeckoSession,
            node: Autofill.Node,
            data: Autofill.NodeData,
        ) {
            if (session.settings.usePrivateMode) return
            val view = geckoViewProvider() ?: return
            if (view.session !== session) return
            autofillManager?.let { afm ->
                runCatching { afm.notifyViewExited(view, data.id) }
            }
        }

        override fun onNodeUpdate(
            session: GeckoSession,
            node: Autofill.Node,
            data: Autofill.NodeData,
        ) {
            if (session.settings.usePrivateMode) return
            val view = geckoViewProvider() ?: return
            if (view.session !== session) return
            val afm = autofillManager ?: return
            val value = AutofillValue.forText(data.value.orEmpty())
            runCatching { afm.notifyValueChanged(view, data.id, value) }
        }

        override fun onSessionCommit(
            session: GeckoSession,
            node: Autofill.Node,
            data: Autofill.NodeData,
        ) {
            if (session.settings.usePrivateMode) return
            val view = geckoViewProvider() ?: return
            if (view.session !== session) return
            autofillManager?.let { afm ->
                runCatching { afm.commit() }
            }
        }
    }
}
