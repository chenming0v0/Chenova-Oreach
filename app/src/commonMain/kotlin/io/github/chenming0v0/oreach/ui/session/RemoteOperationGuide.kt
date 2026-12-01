// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* —— 操控指南：三步 —— */

@Composable
internal fun OperationGuide(
    step: Int,
    onStep: (Int) -> Unit,
    onDone: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .then(
                if (step == 3) Modifier else Modifier.background(Color(0xBD04060C)),
            ),
    ) {
        when (step) {
            1 -> GuideGestures()
            2 -> GuideZones()
            3 -> GuideOperationSpot()
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (step > 1) {
                SinkBox(
                    onClick = { onStep(step - 1) },
                    modifier = Modifier.size(46.dp),
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.14f),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Glyph("chev-l", 22.dp, Color.White, 2.2f)
                    }
                }
            }
            SinkBox(
                onClick = { if (step < 3) onStep(step + 1) else onDone() },
                modifier = Modifier.width(190.dp).height(46.dp),
                shape = RoundedCornerShape(23.dp),
                color = RemotePalette.blue,
                pressedScale = 0.94f,
            ) {
                Row(
                    Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        if (step < 3) "下一步" else "知道了",
                        style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
                    )
                    Spacer(Modifier.width(8.dp))
                    BasicText(
                        "$step/3",
                        style = TextStyle(fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.75f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun BoxScope.GuideGestures() {
    BasicText(
        "指针模式下的手势",
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 34.dp),
        style = TextStyle(
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
            color = Color.White,
        ),
    )
    Row(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 86.dp),
        horizontalArrangement = Arrangement.spacedBy(34.dp),
    ) {
        GuideCard("drag", "按下拖动", "按住屏幕拖，相当于按住左键拖拽")
        GuideCard("pinch", "双指放大", "两指张开放大画面，捏合缩小")
        GuideCard("scroll", "双指滚动", "两指上下滑，相当于滚动滚轮")
    }
}

@Composable
private fun GuideCard(kind: String, label: String, desc: String) {
    val t = rememberLoopFraction(2400)
    Column(
        modifier = Modifier.width(150.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(132.dp, 92.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f)),
                        start = Offset.Zero,
                        end = Offset(132f, 92f),
                    ),
                )
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp)),
        ) {
            when (kind) {
                "drag" -> {
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = 26.dp, y = 0.dp)
                            .width((80 * t).dp)
                            .height(2.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color.Transparent, RemotePalette.blue.copy(alpha = 0.9f)),
                                ),
                            ),
                    )
                    GuideDot(
                        modifier = Modifier.align(Alignment.CenterStart).offset(x = (26 + 80 * t).dp, y = 0.dp),
                    )
                }
                "pinch" -> {
                    val zoom = 1f + 0.65f * (1f - kotlin.math.abs(t * 2f - 1f))
                    Box(
                        Modifier
                            .align(Alignment.Center)
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                            }
                            .size(40.dp, 26.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.White.copy(alpha = 0.22f))
                            .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(5.dp)),
                    )
                    GuideDot(Modifier.align(Alignment.Center).offset(x = 16.dp, y = 12.dp))
                    GuideDot(Modifier.align(Alignment.Center).offset(x = -16.dp, y = -12.dp))
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = 18.dp, top = 10.dp)
                            .width(64.dp)
                            .offset(y = (-30 * t).dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        repeat(5) { index ->
                            Box(
                                Modifier
                                    .fillMaxWidth(if (index % 2 == 0) 0.7f else 1f)
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color.White.copy(alpha = 0.22f)),
                            )
                        }
                    }
                    GuideDot(Modifier.align(Alignment.CenterEnd).offset(x = (-16).dp, y = (14 - 30 * t).dp))
                    GuideDot(Modifier.align(Alignment.CenterEnd).offset(x = (-36).dp, y = (14 - 30 * t).dp))
                }
            }
        }
        BasicText(
            label,
            modifier = Modifier.padding(top = 14.dp),
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        BasicText(
            desc,
            modifier = Modifier.padding(top = 4.dp),
            style = TextStyle(fontSize = 11.5.sp, lineHeight = 17.sp, color = Color.White.copy(alpha = 0.62f), textAlign = TextAlign.Center),
        )
    }
}

@Composable
private fun GuideDot(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(Color.White)
            .border(6.dp, RemotePalette.blue.copy(alpha = 0.35f), CircleShape),
    )
}

@Composable
private fun GuideZones() {
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .width(96.dp),
    ) {
        GuideZone(1, "右键模式", "按住这里时，单击变成右键", Color(0x8C3482FF))
        GuideZone(2, "快捷操作键 2", "敬请期待", Color(0x732FC46B))
        GuideZone(3, "快捷操作键 3", "敬请期待", Color(0x73FFA31A))
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.GuideZone(index: Int, title: String, desc: String, color: Color) {
    Box(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .background(color),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = (-7).dp)
                .size(14.dp)
                .clip(CircleShape)
                .background(Color.White)
                .border(4.dp, Color.White.copy(alpha = 0.25f), CircleShape),
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 112.dp)
                .width(300.dp),
        ) {
            BasicText(
                title,
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
            )
            BasicText(
                desc,
                style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.7f)),
            )
        }
    }
}

@Composable
private fun BoxScope.GuideOperationSpot() {
    Canvas(Modifier.fillMaxSize()) {
        val holeLeft = size.width - 66.dp.toPx()
        val holeTop = 24.dp.toPx()
        val holeW = 60.dp.toPx()
        val holeH = 66.dp.toPx()
        val scrim = Color(0xBD04060C)
        drawRect(scrim, Offset.Zero, Size(size.width, holeTop))
        drawRect(scrim, Offset(0f, holeTop + holeH), Size(size.width, size.height - holeTop - holeH))
        drawRect(scrim, Offset(0f, holeTop), Size(holeLeft, holeH))
        drawRect(scrim, Offset(holeLeft + holeW, holeTop), Size(size.width - holeLeft - holeW, holeH))
        drawRoundRect(
            color = RemotePalette.blue.copy(alpha = 0.9f),
            topLeft = Offset(holeLeft, holeTop),
            size = Size(holeW, holeH),
            cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
        )
    }
    Column(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = 34.dp, end = 92.dp)
            .width(300.dp),
        horizontalAlignment = Alignment.End,
    ) {
        BasicText(
            "在「操作」里开启按键映射",
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        BasicText(
            "为游戏和常用软件准备的键位方案，手机上也能像键盘鼠标一样操作",
            modifier = Modifier.padding(top = 4.dp),
            style = TextStyle(fontSize = 12.5.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.72f), textAlign = TextAlign.End),
        )
    }
}
