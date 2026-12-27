package app.mbrowser.engine

import android.content.Context
import android.content.Intent
import app.mbrowser.R
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Translates GeckoView [GeckoSession.PromptDelegate] events into [WebPromptRequest] and file picker events.
 */
internal class GeckoPromptDelegate(
    private val context: Context,
    private val engine: MBrowserGeckoEngine,
    private val state: GeckoSharedRuntimeState,
    private val actions: AndroidDeviceActions,
) {
    fun build(tabId: String): GeckoSession.PromptDelegate = object : GeckoSession.PromptDelegate {
        override fun onChoicePrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.ChoicePrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> = dispatchWebPrompt(
            prompt = prompt,
            tabId = tabId,
            onUpdate = { reqId, safeComplete -> buildChoicePromptRequest(reqId, tabId, prompt, safeComplete) },
        ) { reqId, safeComplete -> buildChoicePromptRequest(reqId, tabId, prompt, safeComplete) }

        override fun onDateTimePrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.DateTimePrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            dispatchWebPrompt(prompt = prompt, tabId = tabId) { reqId, safeComplete ->
                buildDateTimePromptRequest(reqId, tabId, prompt, safeComplete)
            }

        override fun onColorPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.ColorPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            dispatchWebPrompt(prompt = prompt, tabId = tabId) { reqId, safeComplete ->
                WebPromptRequest.Color(
                    id = reqId,
                    tabId = tabId,
                    title = prompt.title?.takeIf { it.isNotBlank() }
                        ?: appStr(R.string.prompt_choose_color, "Choose color"),
                    defaultValue = prompt.defaultValue?.takeIf { it.isNotBlank() } ?: "#155b5d",
                    predefinedValues = prompt.predefinedValues?.mapNotNull { normalizeHexColor(it) }?.distinct().orEmpty(),
                    onConfirm = { hex -> safeComplete { prompt.confirm(hex) } },
                    onDismiss = { safeComplete { prompt.dismiss() } },
                )
            }

        override fun onAlertPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.AlertPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            dispatchWebPrompt(prompt = prompt, tabId = tabId) { reqId, safeComplete ->
                WebPromptRequest.Alert(
                    id = reqId,
                    tabId = tabId,
                    title = prompt.title?.takeIf { it.isNotBlank() }
                        ?: appStr(R.string.prompt_page_alert, "Page message"),
                    message = prompt.message.orEmpty(),
                    onDismiss = { safeComplete { prompt.dismiss() } },
                )
            }

        override fun onButtonPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.ButtonPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            dispatchWebPrompt(prompt = prompt, tabId = tabId) { reqId, safeComplete ->
                WebPromptRequest.Confirm(
                    id = reqId,
                    tabId = tabId,
                    title = prompt.title?.takeIf { it.isNotBlank() }
                        ?: appStr(R.string.common_confirm, "Confirm"),
                    message = prompt.message.orEmpty(),
                    onConfirm = { positive ->
                        safeComplete {
                            prompt.confirm(
                                if (positive) GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE
                                else GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE,
                            )
                        }
                    },
                    onDismiss = { safeComplete { prompt.dismiss() } },
                )
            }

        override fun onTextPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.TextPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            dispatchWebPrompt(prompt = prompt, tabId = tabId) { reqId, safeComplete ->
                WebPromptRequest.TextInput(
                    id = reqId,
                    tabId = tabId,
                    title = prompt.title?.takeIf { it.isNotBlank() }
                        ?: appStr(R.string.prompt_page_input, "Page prompt"),
                    message = prompt.message.orEmpty(),
                    defaultValue = prompt.defaultValue.orEmpty(),
                    onConfirm = { text -> safeComplete { prompt.confirm(text) } },
                    onDismiss = { safeComplete { prompt.dismiss() } },
                )
            }

        override fun onAuthPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.AuthPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            dispatchWebPrompt(prompt = prompt, tabId = tabId) { reqId, safeComplete ->
                buildAuthPromptRequest(reqId, tabId, prompt, safeComplete)
            }

        override fun onBeforeUnloadPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.BeforeUnloadPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            buildAllowOrDenyPrompt(
                prompt,
                tabId,
                WebAllowPromptKind.BEFORE_UNLOAD,
                appStr(R.string.prompt_before_unload_title, "Leave page?"),
                appStr(R.string.prompt_before_unload_msg, "Your changes may not be saved."),
                "",
            )

        override fun onRepostConfirmPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.RepostConfirmPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            buildAllowOrDenyPrompt(
                prompt,
                tabId,
                WebAllowPromptKind.REPOST_CONFIRM,
                appStr(R.string.prompt_repost_title, "Confirm form resubmission?"),
                appStr(R.string.prompt_repost_msg, "Reloading will resend the form data."),
                "",
            )

        override fun onPopupPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.PopupPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            val target = prompt.targetUri.orEmpty()
            val message = if (target.isNotBlank()) {
                appStr(R.string.prompt_popup_target, "Site is trying to open a new window: %1\$s", target)
            } else {
                appStr(R.string.prompt_popup_generic, "Site is trying to open a popup window.")
            }
            return buildAllowOrDenyPrompt(
                prompt,
                tabId,
                WebAllowPromptKind.POPUP,
                appStr(R.string.prompt_popup_title, "Popup window"),
                message,
                target,
            )
        }

        override fun onSharePrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.SharePrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> = handleSharePrompt(tabId, session, prompt)

        override fun onFilePrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.FilePrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> = handleFilePrompt(tabId, session, prompt)
    }

    private fun buildDateTimePromptRequest(
        reqId: String,
        tabId: String,
        prompt: GeckoSession.PromptDelegate.DateTimePrompt,
        safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit,
    ): WebPromptRequest.DateTime {
        val dtType = when (prompt.type) {
            GeckoSession.PromptDelegate.DateTimePrompt.Type.TIME -> WebDateTimeType.TIME
            GeckoSession.PromptDelegate.DateTimePrompt.Type.DATETIME_LOCAL -> WebDateTimeType.DATETIME_LOCAL
            GeckoSession.PromptDelegate.DateTimePrompt.Type.MONTH -> WebDateTimeType.MONTH
            GeckoSession.PromptDelegate.DateTimePrompt.Type.WEEK -> WebDateTimeType.WEEK
            else -> WebDateTimeType.DATE
        }
        val defaultTitle = when (dtType) {
            WebDateTimeType.DATE -> appStr(R.string.prompt_choose_date, "Choose date")
            WebDateTimeType.TIME -> appStr(R.string.prompt_choose_time, "Choose time")
            WebDateTimeType.DATETIME_LOCAL -> appStr(R.string.prompt_choose_datetime, "Choose date and time")
            WebDateTimeType.MONTH -> appStr(R.string.prompt_choose_month, "Choose month")
            WebDateTimeType.WEEK -> appStr(R.string.prompt_choose_week, "Choose week")
        }
        return WebPromptRequest.DateTime(
            id = reqId,
            tabId = tabId,
            title = prompt.title?.takeIf { it.isNotBlank() } ?: defaultTitle,
            type = dtType,
            defaultValue = prompt.defaultValue.orEmpty(),
            minValue = prompt.minValue.orEmpty(),
            maxValue = prompt.maxValue.orEmpty(),
            stepValue = prompt.stepValue.orEmpty(),
            onConfirm = { value -> safeComplete { prompt.confirm(value) } },
            onDismiss = { safeComplete { prompt.dismiss() } },
        )
    }

    private fun buildAuthPromptRequest(
        reqId: String,
        tabId: String,
        prompt: GeckoSession.PromptDelegate.AuthPrompt,
        safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit,
    ): WebPromptRequest.Auth {
        val opts = prompt.authOptions
        val flags = opts.flags
        val isProxy = (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PROXY) != 0
        val onlyPassword = (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD) != 0
        val previousFailed = (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PREVIOUS_FAILED) != 0
        return WebPromptRequest.Auth(
            id = reqId,
            tabId = tabId,
            title = prompt.title?.takeIf { it.isNotBlank() } ?: if (isProxy) {
                appStr(R.string.prompt_proxy_auth, "Proxy authentication")
            } else {
                appStr(R.string.prompt_site_auth, "Sign in to site")
            },
            message = prompt.message.orEmpty(),
            hostUri = opts.uri.orEmpty(),
            isProxy = isProxy,
            onlyPassword = onlyPassword,
            previousFailed = previousFailed,
            initialUsername = opts.username.orEmpty(),
            initialPassword = opts.password.orEmpty(),
            onConfirmPasswordOnly = { pwd -> safeComplete { prompt.confirm(pwd) } },
            onConfirmCredentials = { user, pwd -> safeComplete { prompt.confirm(user, pwd) } },
            onDismiss = { safeComplete { prompt.dismiss() } },
        )
    }

    private fun buildAllowOrDenyPrompt(
        prompt: GeckoSession.PromptDelegate.BasePrompt,
        tabId: String,
        kind: WebAllowPromptKind,
        defaultTitle: String,
        message: String,
        targetUri: String,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
        dispatchWebPrompt(prompt = prompt, tabId = tabId) { reqId, safeComplete ->
            WebPromptRequest.AllowOrDenyPrompt(
                id = reqId,
                tabId = tabId,
                kind = kind,
                title = prompt.title?.takeIf { it.isNotBlank() } ?: defaultTitle,
                message = message,
                targetUri = targetUri,
                onDecision = { allow ->
                    val response = if (allow) AllowOrDeny.ALLOW else AllowOrDeny.DENY
                    safeComplete {
                        when (prompt) {
                            is GeckoSession.PromptDelegate.BeforeUnloadPrompt -> prompt.confirm(response)
                            is GeckoSession.PromptDelegate.RepostConfirmPrompt -> prompt.confirm(response)
                            is GeckoSession.PromptDelegate.PopupPrompt -> prompt.confirm(response)
                            else -> prompt.dismiss()
                        }
                    }
                },
                onDismiss = { safeComplete { prompt.dismiss() } },
            )
        }

    private fun isLiveVisibleTab(tabId: String, session: GeckoSession): Boolean =
        state.sessions[tabId] === session && (state.visibleTabId == null || state.visibleTabId == tabId)

    private fun handleSharePrompt(
        tabId: String,
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.SharePrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        if (!isLiveVisibleTab(tabId, session)) {
            return GeckoResult.fromValue(prompt.confirm(GeckoSession.PromptDelegate.SharePrompt.Result.ABORT))
        }
        val sharedContent = listOfNotNull(
            prompt.text?.takeIf { it.isNotBlank() },
            prompt.uri?.takeIf { it.isNotBlank() },
        ).joinToString("\n")
        if (sharedContent.isBlank()) {
            return GeckoResult.fromValue(prompt.confirm(GeckoSession.PromptDelegate.SharePrompt.Result.ABORT))
        }
        val launched = runCatching {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                prompt.title?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
                putExtra(Intent.EXTRA_TEXT, sharedContent)
            }
            context.startActivity(
                Intent.createChooser(
                    sendIntent,
                    prompt.title?.takeIf { it.isNotBlank() } ?: appStr(R.string.common_share, "Share"),
                )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
        val status = if (launched) GeckoSession.PromptDelegate.SharePrompt.Result.SUCCESS
        else GeckoSession.PromptDelegate.SharePrompt.Result.FAILURE
        return GeckoResult.fromValue(prompt.confirm(status))
    }

    private fun handleFilePrompt(
        tabId: String,
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.FilePrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val handler = engine.onFilePromptRequest
        if (handler == null || !isLiveVisibleTab(tabId, session)) {
            result.complete(prompt.dismiss())
            return result
        }
        val completed = AtomicBoolean(false)
        val allowMultiple = prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE
        val mimeTypes = normalizeMimeTypesForPicker(prompt.mimeTypes)
        val promptTitle = prompt.title?.takeIf { it.isNotBlank() }
            ?: if (mimeTypes.all { it.startsWith("image/", ignoreCase = true) }) {
                appStr(R.string.common_choose_photos, "Choose photos")
            } else {
                appStr(R.string.common_attach_file, "Attach file")
            }
        prompt.setDelegate(object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(p: GeckoSession.PromptDelegate.BasePrompt) {
                completed.set(true)
            }
        })
        state.mainHandler.post {
            if (!isLiveVisibleTab(tabId, session)) {
                if (completed.compareAndSet(false, true) && !prompt.isComplete) result.complete(prompt.dismiss())
                return@post
            }
            if (!completed.get() && !prompt.isComplete) {
                handler(
                    MBrowserGeckoEngine.WebFilePromptRequest(
                        id = "fp-${UUID.randomUUID()}",
                        title = promptTitle,
                        allowMultiple = allowMultiple,
                        mimeTypes = mimeTypes,
                        captureMode = prompt.capture,
                        onComplete = { uris ->
                            if (!completed.compareAndSet(false, true)) return@WebFilePromptRequest
                            completeFilePrompt(prompt, result, allowMultiple, uris)
                        },
                    ),
                )
            }
        }
        return result
    }

    private fun completeFilePrompt(
        prompt: GeckoSession.PromptDelegate.FilePrompt,
        result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>,
        allowMultiple: Boolean,
        uris: List<android.net.Uri>?,
    ) {
        if (uris.isNullOrEmpty()) {
            state.runOnMain { if (!prompt.isComplete) result.complete(prompt.dismiss()) }
            return
        }
        val submitted = runCatching {
            state.uploadStagingExecutor.execute {
                val staged = actions.stageUrisForWebUpload(uris)
                state.runOnMain {
                    if (prompt.isComplete) return@runOnMain
                    val response = when {
                        staged.isEmpty() -> prompt.dismiss()
                        !allowMultiple -> prompt.confirm(context, staged.first())
                        else -> prompt.confirm(context, staged.toTypedArray())
                    }
                    result.complete(response)
                }
            }
        }.isSuccess
        if (!submitted) {
            state.runOnMain { if (!prompt.isComplete) result.complete(prompt.dismiss()) }
        }
    }

    private fun mapGeckoChoices(
        raw: Array<out GeckoSession.PromptDelegate.ChoicePrompt.Choice>?,
    ): List<WebChoiceOption> {
        if (raw == null || raw.isEmpty()) return emptyList()
        return raw.map { choice ->
            WebChoiceOption(
                id = choice.id.orEmpty(),
                label = choice.label.orEmpty(),
                disabled = choice.disabled,
                selected = choice.selected,
                separator = choice.separator,
                children = mapGeckoChoices(choice.items),
                isGroup = choice.items != null,
            )
        }
    }

    private fun buildChoicePromptRequest(
        reqId: String,
        tabId: String,
        prompt: GeckoSession.PromptDelegate.ChoicePrompt,
        safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit,
    ): WebPromptRequest.Choice {
        val choiceType = when (prompt.type) {
            GeckoSession.PromptDelegate.ChoicePrompt.Type.MENU -> WebChoiceType.MENU
            GeckoSession.PromptDelegate.ChoicePrompt.Type.MULTIPLE -> WebChoiceType.MULTIPLE
            else -> WebChoiceType.SINGLE
        }
        return WebPromptRequest.Choice(
            id = reqId,
            tabId = tabId,
            title = prompt.title?.takeIf { it.isNotBlank() }
                ?: appStr(R.string.prompt_choose_option, "Choose an option"),
            message = prompt.message.orEmpty(),
            type = choiceType,
            choices = mapGeckoChoices(prompt.choices),
            onConfirmSingle = { choiceId -> safeComplete { prompt.confirm(choiceId) } },
            onConfirmMultiple = { ids -> safeComplete { prompt.confirm(ids.toTypedArray()) } },
            onDismiss = { safeComplete { prompt.dismiss() } },
        )
    }

    private fun dispatchWebPrompt(
        prompt: GeckoSession.PromptDelegate.BasePrompt,
        tabId: String,
        onUpdate: ((reqId: String, safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit) -> WebPromptRequest)? = null,
        buildRequest: (reqId: String, safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit) -> WebPromptRequest,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val completed = AtomicBoolean(false)
        val reqId = "wp-${UUID.randomUUID()}"
        val safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit = { responseProvider ->
            if (completed.compareAndSet(false, true)) {
                state.runOnMain {
                    if (!prompt.isComplete) {
                        result.complete(responseProvider())
                    }
                }
            }
        }
        val handler = engine.onWebPromptRequest
        val isProxyAuth = prompt is GeckoSession.PromptDelegate.AuthPrompt &&
            (prompt.authOptions.flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PROXY) != 0
        val isBackgroundTab = state.visibleTabId != null && state.visibleTabId != tabId
        if (handler == null || (isBackgroundTab && !isProxyAuth)) {
            safeComplete { prompt.dismiss() }
            return result
        }
        prompt.setDelegate(object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(p: GeckoSession.PromptDelegate.BasePrompt) {
                completed.set(true)
                state.mainHandler.post { engine.onWebPromptDismissed?.invoke(reqId) }
            }

            override fun onPromptUpdate(p: GeckoSession.PromptDelegate.BasePrompt) {
                if (completed.get() || p.isComplete || onUpdate == null) return
                val updated = onUpdate(reqId, safeComplete)
                state.mainHandler.post {
                    if (!completed.get() && !p.isComplete) {
                        engine.onWebPromptRequest?.invoke(updated)
                    }
                }
            }
        })
        val request = buildRequest(reqId, safeComplete)
        state.mainHandler.post {
            if (!completed.get() && !prompt.isComplete) {
                handler(request)
            }
        }
        return result
    }
}
