// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 引擎缺失提示条：降级展示，不崩溃。 */
@Composable
fun EngineBanner(modifier: Modifier = Modifier) {
    BasicText(
        text = "引擎组件未就绪：连接功能暂不可用。请使用含 mofo_engine.dll 的完整安装包。",
        style = androidx.compose.ui.text.TextStyle(color = Color.White),
        modifier = modifier.background(Color(0xFFB3261E)).padding(12.dp),
    )
}
