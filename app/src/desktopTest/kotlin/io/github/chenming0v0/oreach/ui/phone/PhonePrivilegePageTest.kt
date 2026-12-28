// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PhonePrivilegePageTest {
    @get:Rule val compose = createComposeRule()

    private fun sampleState(selected: String = "accessibility", shizukuReady: Boolean = false) = UiHostControlState(
        selected = selected,
        summary = "普通无障碍尚未就绪，当前可仅观看。",
        items = listOf(
            UiPrivilegeItem("root", "Root", "key", "独立 Root 尚未启用", "使用 Root 直接控制输入与特权截屏。", "申请 Root 授权", detected = false, ready = false),
            UiPrivilegeItem("shizuku", "Shizuku", "bolt", if (shizukuReady) "Shizuku 已就绪" else "需要授予 Oreach Shizuku 权限", "使用 Shizuku 直接控制输入与特权截屏。", "请求 Shizuku 授权", detected = true, ready = shizukuReady),
            UiPrivilegeItem("accessibility", "普通无障碍", "me", "等待开启系统无障碍服务", "仅使用系统无障碍控制输入，连接时仍需系统录屏授权。", "打开无障碍设置", detected = true, ready = false),
        ),
    )

    @Test fun selectingModeRequiresApplyButtonAndKeepsAuthorizeActionSeparate() {
        val selectedCalls = mutableListOf<String>()
        val actionCalls = mutableListOf<String>()
        lateinit var stateHolder: MutableState<UiHostControlState>
        compose.setContent {
            val current = remember { mutableStateOf(sampleState()) }
            stateHolder = current
            OreachTheme(dark = true) {
                Box(Modifier.size(390.dp, 844.dp)) {
                    PrivilegeScreen(
                        status = current.value,
                        select = { id ->
                            selectedCalls += id
                            current.value = current.value.copy(selected = id)
                        },
                        action = { actionCalls += it },
                        recovery = {},
                        grantRecovery = {},
                        background = {},
                        back = {},
                    )
                }
            }
        }

        compose.onNodeWithText("已应用 · 普通无障碍").assertIsDisplayed().assertIsNotEnabled()
        compose.onAllNodesWithText("后台与电池设置").assertCountEquals(1)

        // 点击列表项只切换待应用预览，不直接触发应用保存
        compose.onNodeWithText("Shizuku").performClick()
        assertEquals(emptyList<String>(), selectedCalls)

        // 授权操作行对应当前预览的 Shizuku
        compose.onNodeWithText("请求 Shizuku 授权").assertIsDisplayed().performClick()
        assertEquals(listOf("shizuku"), actionCalls)
        assertEquals(emptyList<String>(), selectedCalls)

        // 点击明确的应用按钮后才生效
        compose.onNodeWithText("应用「Shizuku」").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf("shizuku"), selectedCalls)
        compose.onNodeWithText("已应用 · Shizuku").assertIsDisplayed().assertIsNotEnabled()
    }
}
