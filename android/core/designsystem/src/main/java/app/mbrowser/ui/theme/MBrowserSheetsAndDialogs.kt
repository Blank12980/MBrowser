@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.mbrowser.ui.theme

import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import app.mbrowser.core.designsystem.R
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

val LocalInsideSheet = staticCompositionLocalOf { false }
val LocalKeyboardOverlaysContent = staticCompositionLocalOf { false }

@Composable
fun SheetHeaderBar(
    title: String,
    onClose: () -> Unit,
    extraActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (extraActions != null) extraActions()
                MBrowserIconButton(
                    icon = MBrowserIcons.Close,
                    contentDescription = stringResource(R.string.action_close),
                    onClick = onClose,
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
fun MBrowserBottomSheet(
    title: String,
    onDismiss: () -> Unit,
    extraHeaderActions: (@Composable RowScope.() -> Unit)? = null,
    scrollableBody: Boolean = true,
    dismissible: Boolean = true,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val overlayKeyboard = LocalKeyboardOverlaysContent.current
    MBrowserModalSheet(onDismiss, overlayKeyboard, dismissible = dismissible) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .then(if (overlayKeyboard) Modifier else Modifier.imePadding())
                .navBarBottomUnlessIme(overlayKeyboard),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(c.divider),
                )
            }
            SheetHeaderBar(
                title = title,
                onClose = onDismiss,
                extraActions = extraHeaderActions,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .let { if (scrollableBody) it.verticalScroll(rememberScrollState()) else it }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = body,
            )
            if (footer != null) {
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    content = footer,
                )
            }
        }
    }
}

@Composable
fun MBrowserModalSheet(
    onDismiss: () -> Unit,
    overlayKeyboard: Boolean,
    dismissible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val safeDismiss: () -> Unit = { if (dismissible) onDismiss() }
    CompositionLocalProvider(LocalInsideSheet provides true) {
        if (!overlayKeyboard) {
            ModalBottomSheet(
                onDismissRequest = safeDismiss,
                modifier = Modifier.statusBarsPadding().padding(top = 12.dp),
                sheetState = rememberModalBottomSheetState(
                    skipPartiallyExpanded = true,
                    confirmValueChange = { target -> target != SheetValue.Hidden || dismissible },
                ),
                containerColor = c.surface,
                scrimColor = c.scrim,
                shape = MBrowserTokens.SheetTopShape,
                contentWindowInsets = { WindowInsets(0) },
                dragHandle = null,
                content = {
                    SheetRefreshRate()
                    DialogKeyboardMode(false)
                    if (c.isHighContrast || c.isDark) {
                        HorizontalDivider(thickness = c.controlBorderWidth, color = c.divider)
                    }
                    content()
                },
            )
        } else {
            // Material's sheet applies IME padding to its outer layout.
            Dialog(
                onDismissRequest = safeDismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                SheetRefreshRate(disableWindowAnimation = true)
                DialogKeyboardMode(true)
                val reducedMotion = LocalReducedMotion.current
                val opening = remember { Animatable(if (reducedMotion) 1f else 0f) }
                LaunchedEffect(reducedMotion) {
                    if (reducedMotion) opening.snapTo(1f)
                    else opening.animateTo(1f, tween(durationMillis = 220, easing = MBrowserPressEaseOut))
                }
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.matchParentSize()
                            .drawBehind { drawRect(c.scrim.copy(alpha = c.scrim.alpha * opening.value)) }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = safeDismiss,
                            ),
                    )
                    Surface(
                        modifier = Modifier.align(Alignment.BottomCenter).statusBarsPadding().padding(top = 12.dp)
                            .widthIn(max = 480.dp).fillMaxWidth()
                            .graphicsLayer {
                                val fraction = opening.value
                                translationY = (1f - fraction) * 32.dp.toPx()
                                alpha = fraction
                            }
                            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                        shape = MBrowserTokens.SheetTopShape,
                        color = c.surface,
                        border = if (c.isHighContrast || c.isDark) BorderStroke(c.controlBorderWidth, c.divider) else null,
                    ) {
                        Column(content = content)
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetRefreshRate(disableWindowAnimation: Boolean = false) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val reducedMotion = LocalReducedMotion.current
    DisposableEffect(view, window, reducedMotion, disableWindowAnimation) {
        if (disableWindowAnimation) window?.setWindowAnimations(0)
        if (!reducedMotion) {
            if (Build.VERSION.SDK_INT >= 35) {
                view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)
            } else if (window != null) {
                val display = view.display
                val mode = display?.mode
                val fastest = display?.supportedModes?.filter {
                    it.physicalWidth == mode?.physicalWidth && it.physicalHeight == mode.physicalHeight
                }?.maxOfOrNull { it.refreshRate }
                if (fastest != null && fastest > 60f) {
                    window.attributes = window.attributes.apply { preferredRefreshRate = fastest }
                }
            }
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= 35 && !reducedMotion) {
                view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
            }
        }
    }
}

@Composable
fun Modifier.navBarBottomUnlessIme(
    overlayKeyboard: Boolean = LocalKeyboardOverlaysContent.current,
): Modifier = if (overlayKeyboard) {
    this.navigationBarsPadding()
} else {
    this.windowInsetsPadding(
        WindowInsets.navigationBars.exclude(WindowInsets.ime).only(WindowInsetsSides.Bottom),
    )
}

/** Compose applies IME insets to the content; ensure the dialog window resizes unless overlay mode is active. */
@Composable
fun DialogKeyboardMode(overlaysContent: Boolean) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    SideEffect {
        @Suppress("DEPRECATION")
        window?.setSoftInputMode(
            if (overlaysContent) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            else WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
    }
}
