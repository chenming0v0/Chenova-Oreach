// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import io.github.chenming0v0.oreach.domain.APP_VERSION
import io.github.chenming0v0.oreach.domain.EngineInfo
import io.github.chenming0v0.oreach.domain.ThemeMode
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun SettingsScreen(info: EngineInfo?, theme: ThemeMode, onTheme: (ThemeMode) -> Unit) {
    Section("外观") {
        ThemeMode.entries.forEach { mode ->
            Action((if (mode == theme) "✓  " else "") + mode.label, primary = mode == theme) { onTheme(mode) }
        }
    }
    Section("当前引擎能力") {
        listOf(
            "direct_udp" to "UDP 直连与邀请握手", "stun" to "STUN 地址探测",
            "backend_api" to "HTTPS 账号与服务器接口", "tailscale" to "进程内 Tailscale 隧道",
            "media_host" to "被控端画面采集", "media_client" to "控制端画面解码",
        ).forEach { (key, label) ->
            Text("$label：${when (info?.capabilities?.get(key)) { true -> "引擎支持"; false -> "当前引擎未实现"; null -> "等待引擎信息" }}")
        }
        Hint("本版界面使用手动邀请建立 Ornova 直连。STUN 能力由引擎报告；自动打洞协调、中继、画面与输入入口尚未开放。")
    }
    Section("关于辰夕易达") {
        Text("辰夕易达 $APP_VERSION")
        Text("引擎 ${info?.version ?: "未加载"} · 协议 ${info?.protocol ?: "未知"}")
        PreviewNotice()
        Hint("自有代码：AGPL-3.0-only；miuix：Apache-2.0；Gradle Wrapper：Apache-2.0。未来媒体上游继续保留 GPLv3 许可。")
        val uri = LocalUriHandler.current
        Action("项目源码与许可证") { uri.openUri("https://github.com/chenming0v0/Chenova-Oreach") }
        Action("miuix 项目与许可证") { uri.openUri("https://github.com/compose-miuix-ui/miuix") }
    }
}
