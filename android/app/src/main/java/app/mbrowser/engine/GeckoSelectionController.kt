package app.mbrowser.engine

import app.mbrowser.R
import app.mbrowser.data.ActiveTextSelection
import org.mozilla.geckoview.GeckoSession

/**
 * Tracks active GeckoView text selections and delegates copy/paste/clear actions.
 */
class GeckoSelectionController internal constructor(
    private val actions: AndroidDeviceActions,
    private val onSelectionChanged: () -> ((ActiveTextSelection?) -> Unit)?,
) {
    @Volatile
    private var activeSelection: GeckoSession.SelectionActionDelegate.Selection? = null

    @Volatile
    private var activeSelectionIncognito = false

    fun copyActiveSelection() {
        activeSelection?.let { sel ->
            val txt = sel.text?.trim().orEmpty()
            if (txt.isNotEmpty()) {
                actions.copyToClipboard(
                    appStr(R.string.selection_selected_text, "Selected text"),
                    txt,
                    sensitive = activeSelectionIncognito,
                )
            } else {
                sel.copy()
            }
            sel.hide()
        }
        activeSelection = null
        activeSelectionIncognito = false
        onSelectionChanged()?.invoke(null)
    }

    fun pasteActiveSelection() {
        activeSelection?.paste()
        onSelectionChanged()?.invoke(null)
    }

    fun selectAllActiveSelection() {
        activeSelection?.selectAll()
    }

    fun clearActiveSelection() {
        activeSelection?.unselect()
        activeSelection = null
        activeSelectionIncognito = false
        onSelectionChanged()?.invoke(null)
    }

    internal fun createDelegate(incognito: Boolean = false): GeckoSession.SelectionActionDelegate =
        object : GeckoSession.SelectionActionDelegate {
            override fun onShowActionRequest(
                session: GeckoSession,
                selection: GeckoSession.SelectionActionDelegate.Selection,
            ) {
                val txt = selection.text?.trim().orEmpty()
                if (txt.isNotEmpty()) {
                    activeSelection = selection
                    activeSelectionIncognito = incognito
                    val rect = selection.screenRect
                    val isEditable =
                        (selection.flags and GeckoSession.SelectionActionDelegate.FLAG_IS_EDITABLE) != 0
                    onSelectionChanged()?.invoke(
                        ActiveTextSelection(
                            text = txt,
                            rectLeft = rect?.left ?: 0f,
                            rectTop = rect?.top ?: 0f,
                            rectRight = rect?.right ?: 0f,
                            rectBottom = rect?.bottom ?: 0f,
                            isEditable = isEditable,
                        ),
                    )
                } else {
                    activeSelection = null
                    onSelectionChanged()?.invoke(null)
                }
            }

            override fun onHideAction(session: GeckoSession, reason: Int) {
                activeSelection = null
                onSelectionChanged()?.invoke(null)
            }
        }
}
