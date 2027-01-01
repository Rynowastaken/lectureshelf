package com.ryno.classrecorder.ui.components

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.DshMotion
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.tabular
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

// Android progress is unsigned for both edges. A re-grab must begin at the current
// visible transform, including when it interrupts a previous gesture's return spring.
internal fun signedBackTravel(from: Float, progress: Float, rightEdge: Boolean): Float {
    val end = if (rightEdge) -1f else 1f
    return from + (end - from) * progress.coerceIn(0f, 1f)
}

@Composable
private fun AppPageBackdrop(shared: Boolean, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    if (shared) Box(modifier, content = content) else DshBackdrop(modifier, content)
}

/**
 * Secondary full-screen page frame ported from DSH Go's AppPage in page_frame.dart.
 *
 * Includes built-in Android predictive-back gesture handling, TalkBack & pointer isolation,
 * DshBackdrop Chrome glass refraction, and feathered system-bar veils.
 */
@Composable
fun AppPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    contentMotion: Modifier = Modifier,
    handleBackGesture: Boolean = true,
    sharedBackdrop: Boolean = false,
    hero: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit
) {
    val density = LocalDensity.current
    val reduced = ClassRecorderTheme.reducedMotion
    val listState = rememberLazyListState()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val contentBottom = WindowInsets.navigationBars
        .union(WindowInsets.ime)
        .asPaddingValues()
        .calculateBottomPadding()
    val compactHeader = hero == null
    val titleLineHeight = if (compactHeader) 28.sp else MaterialTheme.typography.titleMedium.lineHeight
    val minBarHeight = with(density) {
        val pillBandHeight = if (titleLineHeight.isSp) titleLineHeight.toDp() + 26.dp else 56.dp
        maxOf(56.dp, pillBandHeight)
    }
    var measuredBarHeightPx by remember { mutableIntStateOf(0) }
    val barHeight = if (measuredBarHeightPx > 0) {
        maxOf(minBarHeight, with(density) { measuredBarHeightPx.toDp() })
    } else {
        minBarHeight
    }
    val topReserved = statusTop + barHeight

    var backProgress by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    var returning by remember { mutableStateOf<Job?>(null) }
    val reduceNow by rememberUpdatedState(reduced)
    if (handleBackGesture) PredictiveBackHandler { progress ->
        returning?.cancel()
        val from = backProgress
        try {
            progress.collect { event ->
                backProgress = if (reduceNow) 0f else
                    signedBackTravel(from, event.progress, event.swipeEdge == BackEventCompat.EDGE_RIGHT)
            }
            onBack()
            backProgress = 0f
        } catch (cancel: CancellationException) {
            // The canceled input coroutine cannot drive the spring. The page's scope can,
            // and is canceled automatically on real dismissal.
            if (reduceNow) backProgress = 0f
            else if (backProgress != 0f) returning = scope.launch {
                animate(backProgress, 0f, animationSpec = spring(dampingRatio = 1f,
                    stiffness = 650f, visibilityThreshold = .0015f)) { p, _ -> backProgress = p }
            }
            throw cancel
        }
    }

    val defaultHeaderPx = with(density) { 72.dp.toPx() }
    var headerHeightPx by remember { mutableFloatStateOf(defaultHeaderPx) }

    val scrollOffsetPx by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex == 0) {
                listState.firstVisibleItemScrollOffset.toFloat()
            } else {
                headerHeightPx + 1000f
            }
        }
    }

    val headerAlpha = (1f - scrollOffsetPx / (headerHeightPx * 0.6f).coerceAtLeast(1f))
        .coerceIn(0f, 1f)
    val barTitleRisePx = with(density) { 20.dp.toPx() }
    val barTitleProgress = ((scrollOffsetPx - headerHeightPx * 0.4f) / barTitleRisePx)
        .coerceIn(0f, 1f)
    val veilFadePx = with(density) { 24.dp.toPx() }
    val veilAlpha = (scrollOffsetPx / veilFadePx).coerceIn(0f, 1f)
    val titleSlideOffsetPx = with(density) { 6.dp.toPx() } * (1f - barTitleProgress)

    val canScrollDown by remember { derivedStateOf { listState.canScrollForward } }
    val bottomVeilAlpha by animateFloatAsState(
        targetValue = if (canScrollDown) 0.94f else 0f,
        animationSpec = DshMotion.quickTween(reduced),
        label = "appPageBottomVeil"
    )

    AppPageBackdrop(sharedBackdrop,
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                if (!reduced && backProgress != 0f) {
                    translationX = 40.dp.toPx() * backProgress
                    val s = 1f - 0.05f * abs(backProgress)
                    scaleX = s
                    scaleY = s
                    alpha = 1f - 0.18f * abs(backProgress)
                }
            }
            .semantics { isTraversalGroup = true }
        // NOTE: there used to be a `pointerInput { awaitPointerEventScope { ... consume() } }`
        // here. It consumed EVERY pointer event on the page root, which stopped the
        // LazyColumn inside from ever seeing a drag - scrolling was dead on every
        // screen that used AppPage, Settings most visibly because its body is the
        // longest. It was never wired to anything: the back-swipe visual below is
        // driven by PredictiveBackHandler, not by this gesture detector.
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize().then(contentMotion)) {
            val (startInset, endInset) = rememberSafeSideInsets(maxWidth)

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = startInset,
                    end = endInset,
                    top = topReserved + if (compactHeader) 12.dp else 0.dp,
                    bottom = contentBottom + 44.dp
                )
            ) {
                if (hero != null) item(key = "__app_page_header__") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { sz ->
                                if (sz.height > 0) {
                                    headerHeightPx = sz.height.toFloat().coerceIn(
                                        with(density) { 40.dp.toPx() },
                                        with(density) { 420.dp.toPx() }
                                    )
                                }
                            }
                            .graphicsLayer {
                                alpha = headerAlpha
                            }
                    ) {
                        hero()
                    }
                }

                content()
            }

            BackdropVeil(
                fromTop = true,
                solidHeight = topReserved,
                feather = 28.dp,
                alpha = veilAlpha,
                modifier = Modifier.align(Alignment.TopCenter)
            )

            BackdropVeil(
                fromTop = false,
                solidHeight = 0.dp,
                feather = navBottom + 4.dp,
                alpha = bottomVeilAlpha * 0.65f,
                modifier = Modifier.align(Alignment.BottomCenter)
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = statusTop)
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = minBarHeight)
                    .onSizeChanged { sz ->
                        if (sz.height > 0 && sz.height != measuredBarHeightPx) {
                            measuredBarHeightPx = sz.height
                        }
                    }
                    .padding(
                        start = AppSpace.floatInset + startInset,
                        end = AppSpace.floatInset + endInset,
                        top = 4.dp,
                        bottom = 4.dp
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassIconButton(
                    icon = DshIcons.ArrowBack,
                    contentDescription = "Back",
                    onClick = onBack
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp),
                    contentAlignment = if (compactHeader) Alignment.CenterStart else Alignment.Center
                ) {
                    if (compactHeader) {
                        // Original Mist detail pages use one permanent title/back row,
                        // not a second oversized heading below the floating back button.
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() }
                        )
                    } else if (barTitleProgress > 0.01f) {
                        GlassSurface(
                            tier = GlassTier.Chrome,
                            shape = AppShape.radiusMd,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                            modifier = Modifier.graphicsLayer {
                                alpha = barTitleProgress
                                translationY = titleSlideOffsetPx
                            }
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                Box(
                    modifier = if (compactHeader) Modifier else Modifier.sizeIn(minWidth = 48.dp),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions
                    )
                }
            }
        }
    }
}

/**
 * Detail-page header ported from DSH Go's PageHero in page_hero.dart.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PageHero(
    title: String,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    subtitle: String? = null,
    tags: List<String> = emptyList(),
    stats: List<Pair<String, String>> = emptyList()
) {
    val dsh = ClassRecorderTheme.dshColors
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 24.dp, top = 4.dp, end = 24.dp, bottom = 20.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(16.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() }
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = dsh.textTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (tags.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                tags.forEach { rawTag ->
                    val label = if (rawTag.startsWith("#")) rawTag else "#$rawTag"
                    QuietTagPill(text = label)
                }
            }
        }

        if (stats.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                stats.forEach { (value, label) ->
                    HeroStat(
                        value = value,
                        label = label,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

private val NumberThenUnitRegex = Regex("""^([0-9][0-9.,:]*)(\s*)([^0-9\s.,:+\-].*)$""")

@Composable
private fun HeroStat(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    val dsh = ClassRecorderTheme.dshColors
    val numberStyle = MaterialTheme.typography.titleLarge.tabular()
    val unitStyle = MaterialTheme.typography.labelMedium.copy(
        color = dsh.textTertiary,
        fontWeight = FontWeight.Normal
    )
    val match = NumberThenUnitRegex.matchEntire(value.trim())

    Column(modifier = modifier) {
        if (match == null) {
            Text(
                text = value,
                style = numberStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            val numPart = match.groupValues[1]
            val unitPart = match.groupValues[2] + match.groupValues[3]
            Text(
                text = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            fontSize = numberStyle.fontSize,
                            fontWeight = numberStyle.fontWeight,
                            fontFeatureSettings = "tnum",
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        append(numPart)
                    }
                    withStyle(
                        SpanStyle(
                            fontSize = unitStyle.fontSize,
                            fontWeight = FontWeight.Normal,
                            color = dsh.textTertiary
                        )
                    ) {
                        append(unitPart)
                    }
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = dsh.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
