// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * 显式预览画面：示意壁纸、任务栏和时钟，不作为正式媒体内容。
 */
@Composable
fun PreviewRemoteDesktopStage(
    state: RemoteSessionState,
    modifier: Modifier = Modifier,
    showTaskbar: Boolean = true,
) {
    Box(modifier.background(RemotePalette.stage)) {
        PreviewRemoteDesktopThumbnail(Modifier.fillMaxSize())
        BasicText("演示", Modifier.align(Alignment.TopCenter).padding(12.dp), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, color = Color.White))
        if (showTaskbar) {
            RemoteTaskbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(22.dp),
            )
        }
    }
}

@Composable
private fun RemoteTaskbar(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.background(Color(0xB814161E)),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(5) { index ->
            Box(
                Modifier
                    .size(11.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (index == 0) Color(0xFF3B82F6) else Color.White.copy(alpha = 0.75f)),
            )
            Spacer(Modifier.width(6.dp))
        }
        Box(Modifier.weight(1f))
        RemoteTaskbarClock(
            modifier = Modifier.padding(end = 10.dp),
        )
    }
}

/** 任务栏时钟：远控画面里只作为示意，按分钟走。 */
@Composable
private fun RemoteTaskbarClock(modifier: Modifier = Modifier) {
    var minuteOfDay by remember { mutableStateOf(9 * 60 + 41) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            minuteOfDay = (minuteOfDay + 1) % (24 * 60)
        }
    }
    BasicText(
        "${minuteOfDay / 60}:${(minuteOfDay % 60).toString().padStart(2, '0')}",
        modifier = modifier,
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 9.5.sp, color = Color.White),
    )
}


/** 显式演示绘图；正式mediaContent不得调用此函数。 */
@Composable
private fun PreviewRemoteDesktopThumbnail(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(RemotePalette.wallA, RemotePalette.wallB),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            ),
        )
        drawCircle(
            color = Color(0x333482FF),
            radius = size.minDimension * 0.55f,
            center = Offset(size.width * 0.78f, size.height * 0.18f),
        )
        drawRect(
            color = Color(0x22FFFFFF),
            topLeft = Offset(size.width * 0.08f, size.height * 0.62f),
            size = Size(size.width * 0.38f, size.height * 0.06f),
        )
        drawRect(
            color = Color(0x14FFFFFF),
            topLeft = Offset(size.width * 0.08f, size.height * 0.72f),
            size = Size(size.width * 0.52f, size.height * 0.05f),
        )
        drawRect(
            color = Color(0xB314161E),
            topLeft = Offset(0f, size.height * 0.9f),
            size = Size(size.width, size.height * 0.1f),
        )
    }
}
