// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.LocalEngine
import dev.chenova.oreach.ui.icon.AppIcons
import dev.chenova.oreach.ui.state.AppUiState
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 设置页：设备名 / 身份指纹 / 密钥导入。 */
@Composable
fun SettingsPage(uiState: AppUiState, onBack: () -> Unit) {
    val identity by uiState.identity.collectAsState()
    val engine = LocalEngine.current
    val scope = rememberCoroutineScope()
    var deviceName by remember(identity.deviceName) { mutableStateOf(identity.deviceName) }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = "设置",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = AppIcons.Back,
                        contentDescription = "返回",
                    )
                }
            },
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        ) {
            item(key = "identity-title") { SmallTitle("本机身份") }
            item(key = "name-input") {
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    TextField(
                        value = deviceName,
                        onValueChange = {
                            deviceName = it
                            uiState.updateDeviceName(it)
                            scope.launch { engine.setDeviceName(it) }
                        },
                        label = "设备名称",
                        singleLine = true,
                    )
                }
            }
            item(key = "fingerprint") {
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    BasicComponent(
                        title = "身份指纹",
                        summary = identity.fingerprint.chunked(4).joinToString(" ").ifEmpty { "尚未生成" },
                        startAction = {
                            Icon(
                                imageVector = AppIcons.Device,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                            )
                        },
                    )
                }
            }
            item(key = "key-title") { SmallTitle("密钥") }
            item(key = "import-key") {
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    ArrowPreference(
                        title = "导入 .ornkey",
                        summary = "从文件导入身份密钥（公钥 + 可选私钥种子）",
                        startAction = {
                            Icon(
                                imageVector = AppIcons.Server,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                            )
                        },
                        onClick = {
                            // M1 骨架：文件选择器与真实导入在 M2 接入
                        },
                    )
                }
            }
            item(key = "about-title") { SmallTitle("关于") }
            item(key = "about") {
                Card(Modifier.fillMaxWidth()) {
                    BasicComponent(title = "MoFo-Remote", summary = "v0.1.0-m1")
                }
            }
        }
    }
}
