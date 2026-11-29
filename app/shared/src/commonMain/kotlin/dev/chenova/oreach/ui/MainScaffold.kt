// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import dev.chenova.oreach.ui.icon.AppIcons
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 主框架：底部导航栏（窄屏）/ 侧边导航栏（宽屏）+ 页面内容。 */
@Composable
fun MainScaffold(
    selectedTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    content: @Composable () -> Unit,
) {
    val wide = isWideScreen()
    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            if (!wide) {
                NavigationBar {
                    MainTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = tab == selectedTab,
                            onClick = { onSelectTab(tab) },
                            icon = tabIcon(tab),
                            label = tab.label,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Row(Modifier.fillMaxSize().padding(innerPadding)) {
            if (wide) {
                NavigationRail {
                    MainTab.entries.forEach { tab ->
                        NavigationRailItem(
                            selected = tab == selectedTab,
                            onClick = { onSelectTab(tab) },
                            icon = tabIcon(tab),
                            label = tab.label,
                        )
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                content()
            }
        }
    }
}

private fun tabIcon(tab: MainTab): ImageVector = when (tab) {
    MainTab.Devices -> AppIcons.Device
    MainTab.Assist -> AppIcons.Assist
    MainTab.Servers -> AppIcons.Server
    MainTab.Profile -> AppIcons.Person
}
