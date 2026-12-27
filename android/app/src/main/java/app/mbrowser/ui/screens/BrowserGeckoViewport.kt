package app.mbrowser.ui.screens

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.viewinterop.AndroidView
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.ChromeScrollSensitivity
import app.mbrowser.ui.theme.LocalReducedMotion
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import kotlin.math.abs
import kotlin.math.hypot

private const val DOCK_HIDE_MS = 320
private const val DOCK_SHOW_MS = 360
private const val DOCK_COLLAPSE_ALPHA_WEIGHT = 0.45f
private const val DOCK_SETTLED_EPSILON = 0.01f
private const val DOCK_HIDDEN_ALPHA_THRESHOLD = 0.99f

@Composable
internal fun AnimatedBottomDockHost(
    dockShouldHide: Boolean,
    dockHeightPx: Int,
    onHeightChanged: (Int) -> Unit,
    onSettledVisibleChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val motion = !LocalReducedMotion.current
    val showEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val hideEasing = remember { CubicBezierEasing(0.4f, 0f, 0.2f, 1f) }
    val collapseFraction by animateFloatAsState(
        targetValue = if (dockShouldHide) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (!motion) 0 else if (dockShouldHide) DOCK_HIDE_MS else DOCK_SHOW_MS,
            easing = if (dockShouldHide) hideEasing else showEasing,
        ),
        label = "browserDockCollapse",
    )
    val settledVisible = !dockShouldHide && collapseFraction <= DOCK_SETTLED_EPSILON
    LaunchedEffect(settledVisible) {
        onSettledVisibleChanged(settledVisible)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { onHeightChanged(it.height) }
            .graphicsLayer {
                translationY = dockHeightPx * collapseFraction
                alpha = if (collapseFraction >= DOCK_HIDDEN_ALPHA_THRESHOLD && dockHeightPx > 0) {
                    0f
                } else {
                    (1f - collapseFraction * DOCK_COLLAPSE_ALPHA_WEIGHT).coerceIn(0f, 1f)
                }
            },
    ) {
        content()
    }
}

internal class GeckoViewportTouchHelper(
    private val touchSlop: Float,
    private val density: Float,
    private val onScrollChanged: () -> ((Boolean) -> Unit),
    private val onMultiTapChanged: () -> ((Int) -> Unit),
    private val sensitivityProvider: () -> ChromeScrollSensitivity,
    private val revealModeProvider: () -> ChromeRevealMode,
    private val coveredProvider: () -> Boolean,
    private val isAtTopProvider: () -> Boolean = { false },
    private val isSettledAtTopProvider: () -> Boolean = isAtTopProvider,
    private val pullEnabledProvider: () -> Boolean = { false },
    private val onPullProgress: () -> ((Float) -> Unit) = { {} },
    private val onPullRefresh: () -> (() -> Unit) = { {} },
) {
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var accumDy = 0f
    private var pullDy = 0f
    private var pullArmed = false
    private var trackingScroll = false
    private var triggeredDir = 0
    private var tapCandidate = false
    private var pullDownTime = 0L
    private var tapDownTime = 0L
    private var tapDownX = 0f
    private var tapDownY = 0f
    private var tapCount = 0
    private var lastTapUpTime = 0L
    private var lastTapUpX = 0f
    private var lastTapUpY = 0f

    fun onTouch(event: MotionEvent) {
        if (coveredProvider()) {
            resetAll()
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> handleDown(event)
            MotionEvent.ACTION_POINTER_DOWN -> resetAll()
            MotionEvent.ACTION_MOVE -> handleMove(event)
            MotionEvent.ACTION_UP -> handleUp(event)
            MotionEvent.ACTION_CANCEL -> resetAll()
        }
    }

    private fun handleDown(event: MotionEvent) {
        downX = event.x
        downY = event.y
        lastY = event.y
        accumDy = 0f
        pullDy = 0f
        // Pull-to-refresh is armed only when the touch starts on a page that is already
        // resting at the very top. Gestures that merely reach the top mid-swipe never refresh.
        pullArmed = pullEnabledProvider() && isSettledAtTopProvider()
        pullDownTime = event.eventTime
        trackingScroll = true
        triggeredDir = 0
        tapCandidate = true
        tapDownTime = event.eventTime
        tapDownX = event.x
        tapDownY = event.y
        val maxRadius = MAX_TAP_RADIUS_DP * density
        val expired = event.eventTime - lastTapUpTime > MAX_INTER_TAP_GAP_MS
        val movedFar = hypot(event.x - lastTapUpX, event.y - lastTapUpY) > maxRadius
        if (tapCount > 0 && (expired || movedFar)) {
            tapCount = 0
        }
    }

    private fun handleMove(event: MotionEvent) {
        if (tapCandidate && (abs(event.x - tapDownX) > touchSlop || abs(event.y - tapDownY) > touchSlop)) {
            tapCandidate = false
        }
        if (!trackingScroll || event.pointerCount != 1) return
        val dx = event.x - downX
        val dyTotal = event.y - downY
        val stepDy = event.y - lastY
        lastY = event.y
        val isVertical = abs(dyTotal) > touchSlop && abs(dyTotal) > abs(dx) * VERTICAL_AXIS_BIAS
        if (!isVertical) {
            handleNonVerticalMove(dx, dyTotal)
            return
        }
        updatePullToRefresh(dyTotal, event.eventTime)
        if (stepDy != 0f) {
            accumDy = if (accumDy != 0f && (accumDy > 0f) != (stepDy > 0f)) stepDy else accumDy + stepDy
        }
        val sensitivity = sensitivityProvider()
        val hideThresholdPx = sensitivity.hideThresholdDp * density
        val showThresholdPx = sensitivity.showThresholdDp * density
        if (accumDy <= -hideThresholdPx) {
            accumDy = 0f
            if (triggeredDir != 1) {
                triggeredDir = 1
                onScrollChanged()(true)
            }
        } else if (accumDy >= showThresholdPx) {
            accumDy = 0f
            if (triggeredDir != -1) {
                triggeredDir = -1
                onScrollChanged()(false)
            }
        }
    }

    private fun handleNonVerticalMove(dx: Float, dyTotal: Float) {
        if (abs(dx) > abs(dyTotal)) {
            disarmPull()
        } else if (pullDy > 0f && dyTotal <= touchSlop) {
            pullDy = 0f
            onPullProgress()(0f)
        }
    }

    private fun updatePullToRefresh(dyTotal: Float, eventTime: Long) {
        if (!pullArmed) return
        // Any upward intent or leaving the top of the page cancels the pull for the whole gesture.
        if (dyTotal < -touchSlop || !isAtTopProvider()) {
            disarmPull()
            return
        }
        pullDy = dyTotal.coerceAtLeast(0f)
        val showAfterPx = PULL_INDICATOR_MIN_DP * density
        val deliberate = eventTime - pullDownTime >= PULL_INDICATOR_DELAY_MS
        val progress = if (pullDy >= showAfterPx && deliberate) {
            (pullDy / (PULL_REFRESH_THRESHOLD_DP * density)).coerceIn(0f, 1f)
        } else {
            0f
        }
        onPullProgress()(progress)
    }

    private fun disarmPull() {
        pullArmed = false
        if (pullDy > 0f) {
            pullDy = 0f
            onPullProgress()(0f)
        }
    }

    private fun handleUp(event: MotionEvent) {
        trackingScroll = false
        val thresholdPx = PULL_REFRESH_THRESHOLD_DP * density
        // A fast swipe is a fling, not a deliberate pull: require a minimum gesture duration.
        val deliberate = event.eventTime - pullDownTime >= PULL_MIN_DURATION_MS
        val triggeredPull = pullArmed && deliberate && pullDy >= thresholdPx && isAtTopProvider()
        pullArmed = false
        if (pullDy > 0f) {
            pullDy = 0f
            onPullProgress()(0f)
        }
        if (triggeredPull) {
            tapCandidate = false
            tapCount = 0
            onPullRefresh()()
            return
        }
        val isTap = tapCandidate && (event.eventTime - tapDownTime) <= MAX_TAP_DURATION_MS
        tapCandidate = false
        if (!isTap) {
            tapCount = 0
            return
        }
        tapCount += 1
        lastTapUpTime = event.eventTime
        lastTapUpX = event.x
        lastTapUpY = event.y
        when (revealModeProvider()) {
            ChromeRevealMode.TRIPLE_TAP_ONLY -> if (tapCount >= TRIPLE_TAP_COUNT) {
                tapCount = 0
                onMultiTapChanged()(TRIPLE_TAP_COUNT)
            }
            ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
            ChromeRevealMode.DOUBLE_TAP_ONLY -> if (tapCount >= DOUBLE_TAP_COUNT) {
                tapCount = 0
                onMultiTapChanged()(DOUBLE_TAP_COUNT)
            }
            ChromeRevealMode.MANUAL_ONLY -> tapCount = 0
        }
    }

    private fun resetAll() {
        trackingScroll = false
        tapCandidate = false
        tapCount = 0
        disarmPull()
    }

    private companion object {
        const val MAX_TAP_DURATION_MS = 300L
        const val MAX_INTER_TAP_GAP_MS = 420L
        const val MAX_TAP_RADIUS_DP = 48f
        const val PULL_REFRESH_THRESHOLD_DP = 112f
        const val PULL_INDICATOR_MIN_DP = 32f
        const val PULL_INDICATOR_DELAY_MS = 120L
        const val PULL_MIN_DURATION_MS = 350L
        const val VERTICAL_AXIS_BIAS = 1.4f
        const val DOUBLE_TAP_COUNT = 2
        const val TRIPLE_TAP_COUNT = 3
    }
}

@Composable
internal fun GeckoViewport(
    session: GeckoSession,
    resumeCounter: Int,
    coveredByAddressEditor: Boolean,
    dynamicToolbarMaxHeightPx: Int,
    verticalClippingPx: Int,
    scrollSensitivity: ChromeScrollSensitivity,
    revealMode: ChromeRevealMode,
    onVerticalScroll: (scrollingDown: Boolean) -> Unit,
    onMultiTap: (tapCount: Int) -> Unit,
    isAtTopProvider: () -> Boolean = { false },
    isSettledAtTopProvider: () -> Boolean = isAtTopProvider,
    pullToRefreshEnabled: Boolean = false,
    onPullProgress: (Float) -> Unit = {},
    onPullRefresh: () -> Unit = {},
    onAttachView: (GeckoView?) -> Unit = {},
) {
    val onScrollChanged by rememberUpdatedState(onVerticalScroll)
    val onTapChanged by rememberUpdatedState(onMultiTap)
    val currentSensitivity by rememberUpdatedState(scrollSensitivity)
    val currentRevealMode by rememberUpdatedState(revealMode)
    val covered by rememberUpdatedState(coveredByAddressEditor)
    val currentAtTop by rememberUpdatedState(isAtTopProvider)
    val currentSettledAtTop by rememberUpdatedState(isSettledAtTopProvider)
    val currentPullEnabled by rememberUpdatedState(pullToRefreshEnabled)
    val currentPullProgress by rememberUpdatedState(onPullProgress)
    val currentPullRefresh by rememberUpdatedState(onPullRefresh)
    val lastMaxHeightHolder = remember { intArrayOf(-1) }
    val lastClippingHolder = remember { intArrayOf(Int.MIN_VALUE) }
    val lastResumeCounter = remember { intArrayOf(resumeCounter) }
    val lastA11yCovered = remember { intArrayOf(-1) }
    AndroidView(
        factory = { context ->
            val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
            val helper = GeckoViewportTouchHelper(
                touchSlop = touchSlop,
                density = context.resources.displayMetrics.density,
                onScrollChanged = { onScrollChanged },
                onMultiTapChanged = { onTapChanged },
                sensitivityProvider = { currentSensitivity },
                revealModeProvider = { currentRevealMode },
                coveredProvider = { covered },
                isAtTopProvider = { currentAtTop() },
                isSettledAtTopProvider = { currentSettledAtTop() },
                pullEnabledProvider = { currentPullEnabled },
                onPullProgress = { currentPullProgress },
                onPullRefresh = { currentPullRefresh },
            )
            GeckoView(context).apply {
                setAutofillEnabled(true)
                setOnTouchListener { _, event ->
                    helper.onTouch(event)
                    false
                }
                onAttachView(this)
            }
        },
        update = { view ->
            val sessionChanged = view.session !== session
            val isPrivate = session.settings.usePrivateMode
            if (sessionChanged) {
                if (view.session != null) view.releaseSession()
                view.setAutofillEnabled(!isPrivate)
                view.importantForAccessibility = if (coveredByAddressEditor) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                } else {
                    View.IMPORTANT_FOR_ACCESSIBILITY_YES
                }
                view.importantForAutofill = if (isPrivate) {
                    View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                } else {
                    View.IMPORTANT_FOR_AUTOFILL_YES
                }
                if (isPrivate) {
                    view.context.getSystemService(android.view.autofill.AutofillManager::class.java)?.cancel()
                }
                view.setSession(session)
            }
            val resumeChanged = resumeCounter != lastResumeCounter[0]
            if (resumeChanged) lastResumeCounter[0] = resumeCounter
            if ((sessionChanged || resumeChanged) && session.isOpen) {
                session.setActive(true)
                session.setFocused(true)
            }
            if (lastMaxHeightHolder[0] != dynamicToolbarMaxHeightPx) {
                lastMaxHeightHolder[0] = dynamicToolbarMaxHeightPx
                view.setDynamicToolbarMaxHeight(dynamicToolbarMaxHeightPx)
            }
            if (lastClippingHolder[0] != verticalClippingPx) {
                lastClippingHolder[0] = verticalClippingPx
                view.setVerticalClipping(verticalClippingPx)
            }
            val coveredFlag = if (coveredByAddressEditor) 1 else 0
            if (lastA11yCovered[0] != coveredFlag) {
                lastA11yCovered[0] = coveredFlag
                view.importantForAccessibility = if (coveredByAddressEditor) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                } else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
        },
        onRelease = { view ->
            onAttachView(null)
            if (view.session != null) view.releaseSession()
        },
        modifier = Modifier.fillMaxSize(),
    )
}
