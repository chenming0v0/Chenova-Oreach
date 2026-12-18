// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package io.github.chenming0v0.oreach.ui.guide

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.session.rememberLoopFraction
import io.github.chenming0v0.oreach.ui.session.SinkBox
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** 重看入口：清空已读后马上从当前界面播起；当前界面没有可播的，回主页。 */
@Stable
class GuideController {
    internal var replayRequest by mutableStateOf(0)
        private set
    private var lastReplay = 0
    internal var skipAction by mutableStateOf<(() -> Unit)?>(null)
    val active get() = skipAction != null

    fun replay() {
        replayRequest++
    }

    internal fun takeReplay(): Boolean {
        if (lastReplay == replayRequest) return false
        lastReplay = replayRequest
        return true
    }

    fun skip(): Boolean {
        val skip = skipAction ?: return false
        skip()
        return true
    }
}

@Composable
fun rememberGuideController(): GuideController = remember { GuideController() }

private data class GuideSession(
    val pageKey: Any?,
    val signed: Boolean,
    val tailscaleOnly: Boolean,
    val tours: List<GuideScreen>,
    val steps: List<GuideStep>,
)

private data class GuidePaintFrame(
    val step: GuideStep,
    val spot: Rect,
    val radiusPx: Float,
    val side: GuideSide?,
    val index: Int,
    val total: Int,
    val late: Boolean,
)

/**
 * 首次引导的通用引擎：压暗画面、高亮一个控件、旁边一句话。
 *
 * 宿主在每个界面最上层放一个 GuideHost，注册好控件位置即可：
 * 第一次打开该界面自动播放；讲到弹窗时通过 [onScene] 替用户打开，讲完收起。
 * 点高亮区域等同「下一步」，可以回上一步，也可以跳过。
 */
@Composable
fun GuideHost(
    registry: GuideRegistry,
    screen: GuideScreen,
    targets: GuideTargets,
    modifier: Modifier = Modifier.fillMaxSize(),
    isPhone: Boolean = false,
    signed: Boolean = true,
    tailscaleOnly: Boolean = false,
    enabled: Boolean = true,
    controller: GuideController? = null,
    onScene: (GuideScene?) -> Unit = {},
    onReplayFallback: () -> Unit = {},
    pageKey: Any? = screen,
    canStart: Boolean = true,
    ownsScene: Boolean = true,
    onKeepScene: () -> Unit = {},
) {
    var session by remember { mutableStateOf<GuideSession?>(null) }
    var index by remember { mutableStateOf(0) }
    var direction by remember { mutableStateOf(1) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var overlaySize by remember { mutableStateOf(Size.Zero) }
    var scene by remember { mutableStateOf<GuideScene?>(null) }
    var shown by remember { mutableStateOf(false) }
    var sceneChanged by remember { mutableStateOf(false) }
    var lastFrame by remember { mutableStateOf<GuidePaintFrame?>(null) }
    val changeScene by rememberUpdatedState(onScene)
    val keepOpen by rememberUpdatedState(onKeepScene)
    val replayFallback by rememberUpdatedState(onReplayFallback)

    fun setScene(next: GuideScene?) {
        sceneChanged = scene != next && next != null
        if (scene == next) return
        scene = next
        changeScene(next)
    }

    fun stop(markSeen: Boolean, keepScene: Boolean = false) {
        val current = session ?: return
        session = null
        controller?.skipAction = null
        if (keepScene && scene != null) {
            scene = null
            keepOpen()
        } else setScene(null)
        if (markSeen) registry.markSeen(current.tours)
    }

    fun moveTo(next: Int) {
        val current = session ?: return
        index = next
        setScene(current.steps[next].scene)
    }

    fun missing(step: GuideStep): Boolean = step.scene != null && step.scene == scene &&
        step.skipWhile.any { targets[it] != null } && targets.find(step) == null

    fun advance(stepDirection: Int) {
        val current = session ?: return
        val from = current.steps.getOrNull(index) ?: return
        var next = index + stepDirection
        val skipped = mutableSetOf<String>()
        while (next in current.steps.indices && missing(current.steps[next])) {
            skipped += current.steps[next].id
            next += stepDirection
        }
        if (next < 0) return
        if (next > current.steps.lastIndex) {
            stop(markSeen = true, keepScene = from.keep)
            return
        }
        direction = stepDirection
        if (skipped.isNotEmpty()) {
            session = current.copy(steps = current.steps.filterNot { it.id in skipped })
            next = current.steps.take(next).count { it.id !in skipped }
        }
        moveTo(next)
    }

    fun dropStep() {
        val current = session ?: return
        val remaining = current.steps.filterIndexed { position, _ -> position != index }
        if (remaining.isEmpty() || direction > 0 && index >= remaining.size) {
            stop(markSeen = shown)
            return
        }
        session = current.copy(steps = remaining)
        moveTo((index + if (direction < 0) -1 else 0).coerceAtLeast(0))
    }

    fun plan(): GuideSession? {
        if (!enabled || !canStart) return null
        val tours = guidePlanFor(screen, isPhone).filterNot(registry::isSeen).mapNotNull { tour ->
            val steps = guideStepsFor(tour, isPhone, signed, tailscaleOnly)
            if (steps.any { it.need && targets.find(it) == null }) return@mapNotNull null
            val existing = steps.filter { it.scene != null || targets.find(it) != null }
            if (existing.isEmpty() || existing.first().scene != null) null else tour to existing
        }
        if (tours.isEmpty()) return null
        return GuideSession(pageKey, signed, tailscaleOnly, tours.map { it.first }, tours.flatMap { it.second })
    }

    fun start(ready: GuideSession) {
        if (session != null) return
        index = 0
        direction = 1
        shown = false
        lastFrame = null
        session = ready
        controller?.skipAction = { stop(markSeen = true) }
        setScene(ready.steps.first().scene)
    }

    val active = session
    val valid = active != null && enabled && active.pageKey == pageKey && active.signed == signed &&
        active.tailscaleOnly == tailscaleOnly && (scene == null || ownsScene) &&
        active.steps.none { it.need && targets.find(it) == null }
    LaunchedEffect(active, valid) {
        if (active != null && !valid && active === session) stop(markSeen = false)
    }

    val candidate = if (active == null) plan() else null
    val latestPlan by rememberUpdatedState { plan() }
    val replay = controller?.replayRequest
    LaunchedEffect(candidate, replay) {
        if (candidate == null) return@LaunchedEffect
        delay(700)
        latestPlan()?.let(::start)
    }
    LaunchedEffect(controller, replay) {
        if (controller?.takeReplay() != true) return@LaunchedEffect
        stop(markSeen = false)
        registry.resetAll()
        val wanted = latestPlan()
        if (wanted != null) start(wanted) else replayFallback()
    }

    DisposableEffect(registry, controller) { onDispose { stop(markSeen = false) } }

    val step = active?.steps?.getOrNull(index)
    val match = step?.let(targets::find)
    val anchor = match?.second
    val absent = step?.let(::missing) == true
    var located by remember(step, anchor?.requester, anchor?.bounds != null) { mutableStateOf(false) }
    LaunchedEffect(active, step, valid, anchor?.requester, anchor?.bounds != null, absent) {
        if (step == null || !valid) return@LaunchedEffect
        if (absent) { dropStep(); return@LaunchedEffect }
        val registered = anchor ?: withTimeoutOrNull(500L) {
            snapshotFlow { targets.find(step)?.second }.filterNotNull().first()
        }
        if (registered?.clipped == true) withTimeoutOrNull(450L) { registered.requester.bringIntoView() }
        val visible = withTimeoutOrNull(150L) { snapshotFlow { targets.find(step)?.second?.bounds }.filterNotNull().first() }
        if (session !== active) return@LaunchedEffect
        if (visible == null) dropStep() else located = true
    }

    val density = LocalDensity.current
    val reduced = LocalPrototypeMotion.current.reduced
    val method = match?.first in setOf(GuideTargetIds.LOGIN_OFFICIAL, GuideTargetIds.LOGIN_SERVER, GuideTargetIds.LOGIN_TS)
    val pad = if (anchor?.clipped == true || scene != null && !method) 0f else with(density) { 6.dp.toPx() }
    val outlineInset = with(density) { 2.dp.toPx() }
    val spotTarget = anchor?.bounds?.takeIf { located }?.let { rect ->
        val maxX = (overlaySize.width - outlineInset).coerceAtLeast(outlineInset)
        val maxY = (overlaySize.height - outlineInset).coerceAtLeast(outlineInset)
        Rect(
            left = (rect.left - origin.x - pad).coerceIn(outlineInset, maxX),
            top = (rect.top - origin.y - pad).coerceIn(outlineInset, maxY),
            right = (rect.right - origin.x + pad).coerceIn(outlineInset, maxX),
            bottom = (rect.bottom - origin.y + pad).coerceIn(outlineInset, maxY),
        ).takeIf { it.width > 0f && it.height > 0f }
    }
    val latestFrame = if (valid && active != null && step != null && spotTarget != null) {
        val counted = active.steps.filterNot { it != step && missing(it) }
        val targetRadius = when {
            method -> 18.dp
            match?.first == GuideTargetIds.WELCOME_LOGIN -> 15.dp
            match?.first == GuideTargetIds.SHELL_DEVICES || match?.first == GuideTargetIds.SHELL_ACTIONS -> 0.dp
            else -> 12.dp
        }
        GuidePaintFrame(match?.first?.let(step::forTarget) ?: step, spotTarget, with(density) { targetRadius.toPx() } + pad,
            step.side, counted.indexOf(step), counted.size, sceneChanged)
    } else null
    if (latestFrame != null) SideEffect {
        lastFrame = latestFrame
        shown = true
    }
    val frame = latestFrame ?: lastFrame
    val entering = valid && frame != null
    val opacity by animateFloatAsState(
        if (entering) 1f else 0f, if (reduced) snap() else tween(if (entering) 350 else 240, easing = OreachMotion.out),
        label = "guide-opacity",
    )
    if (!valid && opacity == 0f) return

    Box(
        modifier = modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .onSizeChanged { overlaySize = Size(it.width.toFloat(), it.height.toFloat()) }
            .then(if (valid) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier.clearAndSetSemantics {})
            .graphicsLayer { alpha = opacity.coerceIn(0f, 1f) },
    ) {
        if (frame != null) {
            val aim = frame.spot
            val interactive = latestFrame != null
            val spotlightEntry = remember(reduced) { Animatable(if (reduced) 1f else 0f) }
            LaunchedEffect(spotlightEntry) {
                if (!reduced) spotlightEntry.animateTo(1f, tween(700, easing = OreachMotion.spring))
            }
            val trackFirstAnchor = frame.index == 0 && (spotlightEntry.isRunning || spotlightEntry.value == 0f)
            val movement = if (reduced || trackFirstAnchor) snap<Float>() else tween<Float>(600, easing = OreachMotion.spring)
            val radiusMovement = if (reduced || trackFirstAnchor) snap<Float>() else tween<Float>(400, easing = OreachMotion.out)
            val colors = OreachTheme.colors
            val scrimColor = if (colors.isDark) Color(0xB804060C) else Color(0x8F0E1422)
            val animatedRadius by animateFloatAsState(frame.radiusPx, radiusMovement, label = "guide-radius")
            val radius = if (trackFirstAnchor) frame.radiusPx else animatedRadius
            val left by animateFloatAsState(aim.left, movement, label = "guide-left")
            val top by animateFloatAsState(aim.top, movement, label = "guide-top")
            val width by animateFloatAsState(aim.width, movement, label = "guide-width")
            val height by animateFloatAsState(aim.height, movement, label = "guide-height")
            val spotLeft = if (trackFirstAnchor) aim.left else left
            val spotTop = if (trackFirstAnchor) aim.top else top
            val spotW = if (trackFirstAnchor) aim.width else width.coerceAtLeast(0f)
            val spotH = if (trackFirstAnchor) aim.height else height.coerceAtLeast(0f)
            val pulseEnabled = !reduced && LocalPrototypeMotion.current.decorations
            val pulse = if (pulseEnabled) OreachMotion.out.transform(rememberLoopFraction(1800)) else 0f
            val spotlightScale = 2.4f - 1.4f * spotlightEntry.value
            val spotlightAlpha = spotlightEntry.value.coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxSize()) {
                val scaledWidth = spotW * spotlightScale
                val scaledHeight = spotH * spotlightScale
                val hole = Rect(Offset(spotLeft + (spotW - scaledWidth) / 2f, spotTop + (spotH - scaledHeight) / 2f),
                    Size(scaledWidth, scaledHeight))
                val corner = CornerRadius(radius.coerceIn(0f, minOf(spotW, spotH) / 2f) * spotlightScale)
                drawPath(Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(Offset.Zero, size))
                    addRoundRect(RoundRect(hole, corner))
                }, scrimColor.copy(alpha = scrimColor.alpha * spotlightAlpha))
                drawRoundRect(
                    color = colors.primary.copy(alpha = spotlightAlpha),
                    topLeft = hole.topLeft,
                    size = hole.size,
                    cornerRadius = corner,
                    style = Stroke(width = 2.dp.toPx() * spotlightScale),
                )
            }
            Box(
                modifier = Modifier
                    .offset { IntOffset(spotLeft.roundToInt(), spotTop.roundToInt()) }
                    .size(
                        with(density) { spotW.toDp() },
                        with(density) { spotH.toDp() },
                    )
                    .then(if (interactive) Modifier.pointerInput(frame.step.id, index) { detectTapGestures { advance(1) } } else Modifier),
            ) {
                Canvas(Modifier.fillMaxSize().graphicsLayer {
                    scaleX = spotlightScale
                    scaleY = spotlightScale
                    alpha = if (pulseEnabled) spotlightAlpha * .9f * (1f - pulse) else 0f
                }) {
                    val expansion = (2.dp + 14.dp * pulse).toPx()
                    drawRoundRect(colors.primary,
                        topLeft = Offset(-expansion, -expansion),
                        size = Size(size.width + expansion * 2f, size.height + expansion * 2f),
                        cornerRadius = CornerRadius(radius + expansion),
                        style = Stroke(2.dp.toPx()))
                }
            }

            val entry = remember(frame.step.id, frame.step.targetId) { Animatable(if (reduced) 1f else 0f) }
            var bubbleW by remember(entry) { mutableStateOf(0) }
            var bubbleH by remember(entry) { mutableStateOf(0) }
            LaunchedEffect(entry, reduced) {
                if (reduced) entry.snapTo(1f)
                else entry.animateTo(1f, tween(500, if (frame.late) 400 else 120, OreachMotion.spring))
            }
            if (entry.value > 0f) {
                val widthPx = with(density) { 312.dp.toPx() }
                val bubbleWidth = if (bubbleW in 1..widthPx.toInt()) bubbleW.toFloat() else widthPx
                val bubbleHeight = if (bubbleH > 0) bubbleH.toFloat() else with(density) { 132.dp.toPx() }
                val placement = placeBubble(
                    spot = Rect(spotLeft, spotTop, spotLeft + spotW, spotTop + spotH),
                    bubbleW = bubbleWidth,
                    bubbleH = bubbleHeight,
                    screenW = overlaySize.width,
                    screenH = overlaySize.height,
                    preferred = frame.side,
                    density = density.density,
                )
                GuideBubble(
                    step = frame.step,
                    isPhone = isPhone,
                    index = frame.index,
                    total = frame.total,
                    spot = Rect(spotLeft, spotTop, spotLeft + spotW, spotTop + spotH),
                    position = placement.first,
                    side = placement.second,
                    bubbleW = bubbleWidth,
                    bubbleH = bubbleHeight,
                    interactive = interactive,
                    onMeasure = { w, h ->
                        bubbleW = w
                        bubbleH = h
                    },
                    onBack = { advance(-1) },
                    onSkip = { stop(markSeen = true) },
                    onNext = { advance(1) },
                    modifier = Modifier.graphicsLayer {
                        alpha = entry.value.coerceIn(0f, 1f)
                        translationY = 16.dp.toPx() * (1f - entry.value)
                        scaleX = .985f + .015f * entry.value
                        scaleY = scaleX
                    },
                )
            }
        }
    }
}

/** 气泡优先摆在指定一侧，放不下就换；控件比画面还高时直接叠在里面。 */
internal fun placeBubble(
    spot: Rect,
    bubbleW: Float,
    bubbleH: Float,
    screenW: Float,
    screenH: Float,
    preferred: GuideSide?,
    density: Float = 1f,
): Pair<Offset, GuideSide> {
    val gap = 12f * density
    val edge = 12f * density
    val fits = mapOf(
        GuideSide.BOTTOM to (spot.bottom + gap + bubbleH <= screenH - edge),
        GuideSide.TOP to (spot.top - gap - bubbleH >= edge),
        GuideSide.RIGHT to (spot.right + gap + bubbleW <= screenW - edge),
        GuideSide.LEFT to (spot.left - gap - bubbleW >= edge),
    )
    val order = listOfNotNull(preferred, GuideSide.BOTTOM, GuideSide.TOP, GuideSide.RIGHT, GuideSide.LEFT)
    val side = when {
        preferred == null && spot.height > screenH * 0.45f -> GuideSide.INSIDE
        else -> order.firstOrNull { fits[it] == true } ?: GuideSide.INSIDE
    }
    val x: Float
    val y: Float
    if (side == GuideSide.LEFT || side == GuideSide.RIGHT) {
        x = if (side == GuideSide.RIGHT) spot.right + gap else spot.left - gap - bubbleW
        y = (spot.center.y - bubbleH / 2f).coerceIn(edge, (screenH - edge - bubbleH).coerceAtLeast(edge))
    } else {
        x = (spot.center.x - bubbleW / 2f).coerceIn(edge, (screenW - edge - bubbleW).coerceAtLeast(edge))
        y = when (side) {
            GuideSide.BOTTOM -> spot.bottom + gap
            GuideSide.TOP -> spot.top - gap - bubbleH
            else -> spot.bottom - bubbleH - 24f * density
        }
        if (side != GuideSide.INSIDE) {
            return Offset(x, y.coerceIn(edge, (screenH - edge - bubbleH).coerceAtLeast(edge))) to side
        }
    }
    // INSIDE 的横向夹边沿用上面的计算
    val ix = if (side == GuideSide.INSIDE) {
        (spot.center.x - bubbleW / 2f).coerceIn(edge, (screenW - edge - bubbleW).coerceAtLeast(edge))
    } else {
        x
    }
    return Offset(ix, y.coerceIn(edge, (screenH - edge - bubbleH).coerceAtLeast(edge))) to side
}

@Composable
private fun GuideBubble(
    step: GuideStep,
    isPhone: Boolean,
    index: Int,
    total: Int,
    spot: Rect,
    position: Offset,
    side: GuideSide,
    bubbleW: Float,
    bubbleH: Float,
    interactive: Boolean,
    onMeasure: (Int, Int) -> Unit,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = OreachTheme.colors
    val last = index == total - 1
    Box(
        modifier = Modifier
            .offset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }
            .then(modifier)
            .widthIn(max = 312.dp)
            .onSizeChanged { onMeasure(it.width, it.height) }
            .then(if (interactive) Modifier.semantics { dialog(); contentDescription = "引导" } else Modifier.clearAndSetSemantics {})
            .shadow(22.dp, RoundedCornerShape(20.dp), clip = false)
            .background(colors.dialog, RoundedCornerShape(20.dp))
            .border(1.dp, colors.divider, RoundedCornerShape(20.dp)),
    ) {
        val density = LocalDensity.current
        val ax = with(density) {
            when (side) {
                GuideSide.BOTTOM, GuideSide.TOP ->
                    (spot.center.x - position.x - 6.dp.toPx()).coerceIn(16.dp.toPx(), bubbleW - 28.dp.toPx())
                else -> 0f
            }
        }
        val ay = with(density) {
            when (side) {
                GuideSide.LEFT, GuideSide.RIGHT ->
                    (spot.center.y - position.y - 6.dp.toPx()).coerceIn(16.dp.toPx(), bubbleH - 28.dp.toPx())
                else -> 0f
            }
        }
        if (side != GuideSide.INSIDE) {
            Box(
                Modifier
                    .offset {
                        IntOffset(
                            (when (side) {
                                GuideSide.RIGHT -> -5.dp.toPx()
                                GuideSide.LEFT -> bubbleW - 7.dp.toPx()
                                else -> ax + 6.dp.toPx() - 6.dp.toPx()
                            }).roundToInt(),
                            (when (side) {
                                GuideSide.BOTTOM -> -5.dp.toPx()
                                GuideSide.TOP -> bubbleH - 7.dp.toPx()
                                else -> ay + 6.dp.toPx() - 6.dp.toPx()
                            }).roundToInt(),
                        )
                    }
                    .size(12.dp)
                    .graphicsLayer { rotationZ = 45f }
                    .background(colors.dialog, RoundedCornerShape(3.dp)),
            )
        }
        val text = step.text(isPhone)
        Column(Modifier.width(IntrinsicSize.Max).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp)) {
            BasicText(
                step.title,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                text,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, lineHeight = 21.6.sp,
                    lineBreak = LineBreak.Paragraph, color = colors.onSurface.copy(alpha = 0.72f)),
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!last) {
                    SinkText(
                        text = "跳过",
                        onClick = onSkip.takeIf { interactive },
                        modifier = Modifier.height(32.dp),
                        color = colors.onSurface2,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (index > 0) {
                    SinkBox(
                        onClick = onBack.takeIf { interactive },
                        modifier = Modifier.size(32.dp).then(if (interactive) Modifier.semantics { contentDescription = "上一步" } else Modifier),
                        shape = CircleShape,
                        color = colors.surface3,
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            GlyphChevron(colors.onSurface)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                }
                SinkBox(
                    onClick = onNext.takeIf { interactive },
                    modifier = Modifier.height(32.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.primary,
                    pressedScale = 0.93f,
                ) {
                    Row(
                        Modifier.fillMaxHeight().padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            if (last) "知道了" else "下一步",
                            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onPrimary),
                        )
                        if (total > 1) {
                            Spacer(Modifier.width(6.dp))
                            BasicText(
                                "${index + 1}/$total",
                                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onPrimary.copy(alpha = 0.75f)),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SinkText(
    text: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    color: Color,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, color = color))
    }
}

@Composable
private fun GlyphChevron(color: Color) {
    Canvas(Modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.62f, h * 0.22f)
            lineTo(w * 0.36f, h * 0.5f)
            lineTo(w * 0.62f, h * 0.78f)
        }
        drawPath(path, color, style = Stroke(width = 2.2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round))
    }
}
