// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.guide

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.session.rememberLoopFraction
import io.github.chenming0v0.oreach.ui.session.SinkBox
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 引导控件登记表。界面把每个可圈住的控件用 [guideTarget] 注册进来，
 * 引导按 id 找到它当前的位置；滚动、换页后重新注册即可。
 */
@Stable
class GuideTargets {
    private val rects = mutableStateMapOf<String, Rect>()

    fun put(id: String, rect: Rect) {
        rects[id] = rect
    }

    fun remove(id: String) {
        rects.remove(id)
    }

    fun get(id: String): Rect? = rects[id]

    fun clear() {
        rects.clear()
    }
}

fun Modifier.guideTarget(targets: GuideTargets, id: String): Modifier = onGloballyPositioned { coords ->
    targets.put(id, coords.boundsInRoot())
}

/** 重看入口：清空已读后马上从当前界面播起；当前界面没有可播的，回主页。 */
@Stable
class GuideController {
    internal var replayRequest by mutableStateOf(0)
        private set

    fun replay() {
        replayRequest++
    }
}

@Composable
fun rememberGuideController(): GuideController = remember { GuideController() }

private data class GuideSession(
    val base: GuideScreen,
    val tours: List<GuideScreen>,
    val steps: List<GuideStep>,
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
) {
    var session by remember { mutableStateOf<GuideSession?>(null) }
    var index by remember { mutableStateOf(0) }
    var direction by remember { mutableStateOf(1) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var bubbleW by remember { mutableStateOf(0) }
    var bubbleH by remember { mutableStateOf(0) }
    var bubbleReady by remember { mutableStateOf(false) }
    var overlaySize by remember { mutableStateOf(Size.Zero) }
    var sceneOpen by remember { mutableStateOf(false) }

    fun setScene(scene: GuideScene?) {
        if (scene != null) {
            onScene(scene)
            sceneOpen = true
        } else if (sceneOpen) {
            onScene(null)
            sceneOpen = false
        }
    }

    fun stop(markSeen: Boolean, keepScene: Boolean = false) {
        val current = session ?: return
        session = null
        if (markSeen) registry.markSeen(current.tours)
        if (!keepScene) setScene(null)
    }

    fun moveTo(next: Int) {
        val current = session ?: return
        val previous = current.steps.getOrNull(index)
        index = next
        val step = current.steps[next]
        if (previous?.scene != step.scene) {
            setScene(null)
            setScene(step.scene)
        }
    }

    fun advance(stepDirection: Int, markOnEnd: Boolean = true) {
        val current = session ?: return
        val from = current.steps.getOrNull(index) ?: return
        direction = stepDirection
        // 先让 moveTo 打开场景，布局登记目标后再决定是否跳过。
        val next = index + stepDirection
        if (next !in current.steps.indices) {
            stop(markSeen = markOnEnd && stepDirection > 0, keepScene = from.keep)
            return
        }
        moveTo(next)
    }

    fun start(force: Boolean) {
        if (!enabled) {
            if (force) onReplayFallback()
            return
        }
        val plan = guidePlanFor(screen, isPhone)
        val tours = plan.filter { force || !registry.isSeen(it) }
        val built = tours.mapNotNull { tourScreen ->
            val tourSteps = guideStepsFor(tourScreen, isPhone, signed, tailscaleOnly)
            if (tourSteps.isEmpty()) return@mapNotNull null
            val first = tourSteps.first()
            if (first.need && targets.get(first.targetId) == null) return@mapNotNull null
            tourScreen to tourSteps
        }
        val steps = built.flatMap { it.second }
        val first = steps.firstOrNull()
        if (first == null) {
            if (force) onReplayFallback()
            return
        }
        index = 0
        direction = 1
        session = GuideSession(screen, built.map { it.first }, steps)
        setScene(first.scene)
    }

    LaunchedEffect(screen, enabled, signed, tailscaleOnly) {
        session = null
        setScene(null)
        if (!enabled || registry.isSeen(screen)) return@LaunchedEffect
        delay(700)
        if (!registry.isSeen(screen)) start(force = false)
    }

    LaunchedEffect(controller?.replayRequest) {
        val request = controller?.replayRequest ?: 0
        if (request == 0) return@LaunchedEffect
        registry.resetAll()
        session = null
        setScene(null)
        start(force = true)
    }

    DisposableEffect(screen) {
        onDispose {
            if (session != null) {
                session = null
                setScene(null)
            }
        }
    }

    val active = session
    val step = active?.steps?.getOrNull(index)

    LaunchedEffect(active, index) {
        bubbleReady = false
        bubbleW = 0
        bubbleH = 0
        if (step == null) return@LaunchedEffect
        delay(if (step.scene != null) 400 else 120)
        bubbleReady = true
    }

    val rawRect = step?.let { targets.get(it.targetId) }
    LaunchedEffect(active, index, rawRect) {
        if (step == null || rawRect != null) return@LaunchedEffect
        delay(1400)
        if (targets.get(step.targetId) == null) advance(direction, markOnEnd = false)
    }

    if (active == null || step == null) return

    val density = LocalDensity.current
    val pad = with(density) { 6.dp.toPx() }
    val spotTarget = rawRect?.let { rect ->
        Rect(
            left = max(rect.left - origin.x - pad, 0f),
            top = max(rect.top - origin.y - pad, 0f),
            right = rect.right - origin.x + pad,
            bottom = rect.bottom - origin.y + pad,
        )
    }

    val spotLeft by animateFloatAsState(
        spotTarget?.left ?: 0f,
        spring(dampingRatio = 0.78f, stiffness = 190f),
        label = "guide-left",
    )
    val spotTop by animateFloatAsState(
        spotTarget?.top ?: 0f,
        spring(dampingRatio = 0.78f, stiffness = 190f),
        label = "guide-top",
    )
    val spotW by animateFloatAsState(
        spotTarget?.width ?: 0f,
        spring(dampingRatio = 0.78f, stiffness = 190f),
        label = "guide-width",
    )
    val spotH by animateFloatAsState(
        spotTarget?.height ?: 0f,
        spring(dampingRatio = 0.78f, stiffness = 190f),
        label = "guide-height",
    )
    val pulse = rememberLoopFraction(1800)
    val colors = OreachTheme.colors
    val scrimColor = if (colors.isDark) Color(0xB804060C) else Color(0x8F0E1422)
    val spotShape = RoundedCornerShape(14.dp)

    Box(
        modifier = modifier
            .onGloballyPositioned { origin = it.boundsInRoot().topLeft }
            .onSizeChanged { overlaySize = Size(it.width.toFloat(), it.height.toFloat()) }
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (spotTarget == null) {
                drawRect(scrimColor)
            } else {
                val l = spotLeft
                val t = spotTop
                val r = l + spotW
                val b = t + spotH
                drawRect(scrimColor, Offset.Zero, Size(size.width, t.coerceAtLeast(0f)))
                drawRect(
                    scrimColor,
                    Offset(0f, b),
                    Size(size.width, (size.height - b).coerceAtLeast(0f)),
                )
                drawRect(scrimColor, Offset(0f, t), Size(l.coerceAtLeast(0f), (b - t).coerceAtLeast(0f)))
                drawRect(
                    scrimColor,
                    Offset(r, t),
                    Size((size.width - r).coerceAtLeast(0f), (b - t).coerceAtLeast(0f)),
                )
                drawRoundRect(
                    color = colors.primary,
                    topLeft = Offset(l, t),
                    size = Size(spotW, spotH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx()),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }

        if (spotTarget != null) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(spotLeft.roundToInt(), spotTop.roundToInt()) }
                    .size(
                        with(density) { spotW.toDp() },
                        with(density) { spotH.toDp() },
                    )
                    .pointerInput(index) {
                        detectTapGestures { advance(1) }
                    },
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1f + 0.1f * pulse
                            scaleY = 1f + 0.1f * pulse
                            alpha = 0.9f * (1f - pulse)
                        }
                        .border(2.dp, colors.primary, spotShape),
                )
            }

            if (bubbleReady) {
                val widthPx = with(density) { 312.dp.toPx() }
                val bubbleWidth = if (bubbleW in 1..widthPx.toInt()) bubbleW.toFloat() else widthPx
                val bubbleHeight = if (bubbleH > 0) bubbleH.toFloat() else with(density) { 132.dp.toPx() }
                val placement = placeBubble(
                    spot = Rect(spotLeft, spotTop, spotLeft + spotW, spotTop + spotH),
                    bubbleW = bubbleWidth,
                    bubbleH = bubbleHeight,
                    screenW = overlaySize.width,
                    screenH = overlaySize.height,
                    preferred = step.side,
                )
                GuideBubble(
                    step = step,
                    isPhone = isPhone,
                    index = index,
                    total = active.steps.size,
                    spot = Rect(spotLeft, spotTop, spotLeft + spotW, spotTop + spotH),
                    position = placement.first,
                    side = placement.second,
                    bubbleW = bubbleWidth,
                    bubbleH = bubbleHeight,
                    onMeasure = { w, h ->
                        bubbleW = w
                        bubbleH = h
                    },
                    onBack = { if (index > 0) advance(-1) },
                    onSkip = { stop(markSeen = true) },
                    onNext = {
                        if (index == active.steps.size - 1) {
                            stop(markSeen = true, keepScene = step.keep)
                        } else {
                            advance(1)
                        }
                    },
                )
            }
        }
    }
}

/** 气泡优先摆在指定一侧，放不下就换；控件比画面还高时直接叠在里面。 */
private fun placeBubble(
    spot: Rect,
    bubbleW: Float,
    bubbleH: Float,
    screenW: Float,
    screenH: Float,
    preferred: GuideSide?,
): Pair<Offset, GuideSide> {
    val gap = 12f
    val edge = 12f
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
            else -> spot.bottom - bubbleH - 24f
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
    onMeasure: (Int, Int) -> Unit,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onNext: () -> Unit,
) {
    val colors = OreachTheme.colors
    val last = index == total - 1
    Box(
        modifier = Modifier
            .offset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }
            .widthIn(max = 312.dp)
            .onSizeChanged { onMeasure(it.width, it.height) }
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
                    .background(colors.dialog),
            )
        }
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
        ) {
            BasicText(
                step.title,
                style = TextStyle(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                step.text(isPhone),
                style = TextStyle(fontSize = 13.5.sp, lineHeight = 21.sp, color = colors.onSurface.copy(alpha = 0.72f)),
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!last) {
                    SinkText(
                        text = "跳过",
                        onClick = onSkip,
                        modifier = Modifier.height(32.dp),
                        color = colors.onSurface2,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (index > 0) {
                    SinkBox(
                        onClick = onBack,
                        modifier = Modifier.size(32.dp),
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
                    onClick = onNext,
                    modifier = Modifier.height(32.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.primary,
                    pressedScale = 0.93f,
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            if (last) "知道了" else "下一步",
                            style = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onPrimary),
                        )
                        if (total > 1) {
                            Spacer(Modifier.width(6.dp))
                            BasicText(
                                "${index + 1}/$total",
                                style = TextStyle(fontSize = 11.5.sp, color = colors.onPrimary.copy(alpha = 0.75f)),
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
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = TextStyle(fontSize = 13.5.sp, color = color))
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
