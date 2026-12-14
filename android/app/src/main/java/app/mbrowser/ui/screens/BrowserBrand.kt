package app.mbrowser.ui.screens

import android.graphics.PathMeasure
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import app.mbrowser.R
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.viewmodel.StartupPhase

private val StartupEaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

@Composable
fun MBrowserMark(
    modifier: Modifier = Modifier,
    fraction: Float = 1f,
    showContainer: Boolean = true,
    strokeColor: Color? = null,
    barColor: Color? = null,
) {
    val colors = MBrowserColors
    val resolvedStroke = strokeColor ?: colors.ink
    val resolvedBar = barColor ?: colors.accent
    val symbol = remember {
        PathMeasure(
            PathParser.createPathFromPathData(
                "M11 43V23C11 13.5 23.5 13.5 26.5 22L32 35.5L37.5 22C40.5 13.5 53 13.5 53 23V43",
            ),
            false,
        )
    }
    val canvasModifier = modifier
        .aspectRatio(1f)
        .let { base ->
            if (showContainer) base.clip(CircleShape).background(colors.accentQuiet) else base
        }
    Canvas(canvasModifier) {
        scale(size.minDimension / 64f, pivot = Offset.Zero) {
            val mark = android.graphics.Path()
            val outline = (fraction / 0.80f).coerceIn(0f, 1f)
            symbol.getSegment(0f, symbol.length * outline, mark, true)
            if (outline > 0f) {
                drawPath(
                    mark.asComposePath(),
                    resolvedStroke,
                    style = Stroke(7.2f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            val underline = ((fraction - 0.78f) / 0.22f).coerceIn(0f, 1f)
            if (underline > 0f) {
                val halfWidth = 13f * underline
                drawLine(
                    color = resolvedBar,
                    start = Offset(32f - halfWidth, 53.5f),
                    end = Offset(32f + halfWidth, 53.5f),
                    strokeWidth = 5.4f,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
fun BrowserStartup(phase: StartupPhase, modifier: Modifier = Modifier) {
    val c = MBrowserColors
    val motion = !LocalReducedMotion.current
    var started by remember { mutableStateOf(!motion) }
    LaunchedEffect(motion) {
        if (motion) started = true
    }
    val mark by animateFloatAsState(
        targetValue = if (!motion || started) 1f else 0f,
        animationSpec = tween(durationMillis = if (motion) 520 else 0, easing = StartupEaseOut),
        label = "startup-mark",
    )
    val markScale by animateFloatAsState(
        targetValue = if (!motion || started) 1f else 0.94f,
        animationSpec = tween(durationMillis = if (motion) 420 else 0, easing = StartupEaseOut),
        label = "startup-mark-scale",
    )
    val titleReveal by animateFloatAsState(
        targetValue = if (!motion || started) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (motion) 260 else 0,
            delayMillis = if (motion) 120 else 0,
            easing = StartupEaseOut,
        ),
        label = "startup-title",
    )
    val progress by animateFloatAsState(
        targetValue = phase.progress,
        animationSpec = tween(durationMillis = if (motion) 220 else 0, easing = StartupEaseOut),
        label = "startup-progress",
    )
    val activeStep = when (phase) {
        StartupPhase.PROFILE -> 0
        StartupPhase.ENGINE -> 1
        StartupPhase.SESSION, StartupPhase.READY -> 2
    }
    val stepTitles = listOf(
        stringResource(R.string.brand_profile),
        stringResource(R.string.brand_engine),
        stringResource(R.string.screen_tabs),
    )

    Box(modifier.fillMaxSize().background(c.canvas), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(horizontal = 24.dp),
        ) {
            MBrowserMark(
                modifier = Modifier
                    .size(96.dp)
                    .graphicsLayer {
                        scaleX = markScale
                        scaleY = markScale
                    },
                fraction = mark,
            )
            Text(
                text = "MBrowser",
                style = MaterialTheme.typography.headlineMedium,
                color = c.ink,
                modifier = Modifier.graphicsLayer {
                    alpha = titleReveal
                    translationY = (1f - titleReveal) * 10.dp.toPx()
                },
            )
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .width(184.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = c.accent,
                trackColor = c.surfaceQuiet,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                stepTitles.forEachIndexed { idx, label ->
                    val doneOrActive = idx <= activeStep
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (doneOrActive) c.accent else c.divider),
                        )
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (doneOrActive) c.ink else c.inkSecondary,
                        )
                    }
                }
            }
            AnimatedContent(
                targetState = phase.label,
                transitionSpec = {
                    fadeIn(tween(if (motion) 160 else 0)) togetherWith fadeOut(tween(if (motion) 110 else 0))
                },
                label = "startup-phase-label",
            ) { label ->
                Text(label, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
        }
    }
}
