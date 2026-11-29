// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.ui.component.GlassCard
import dev.chenova.oreach.ui.state.AppUiState
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 远程协助：用设备指纹 + 6 位验证码发起一次远控（对齐 UU 远程的协助页）。 */
@Composable
fun RemoteAssistPage(uiState: AppUiState, onStart: (String) -> Unit) {
    var fingerprint by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val ready = fingerprint.isNotBlank() && code.length == 6

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = "远程协助")
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        ) {
            item(key = "assist-card") {
                GlassCard {
                    Column(Modifier.padding(18.dp)) {
                        Text("远控伙伴设备", style = MiuixTheme.textStyles.title4)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "通过其他设备的【设备指纹】及【验证码】启动远程控制",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(16.dp))
                        TextField(
                            value = fingerprint,
                            onValueChange = { fingerprint = it },
                            label = "伙伴的设备指纹",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(12.dp))
                        TextField(
                            value = code,
                            onValueChange = { value ->
                                code = value.filter { it.isDigit() }.take(6)
                            },
                            label = "6 位验证码",
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = { onStart(fingerprint.trim()) },
                            enabled = ready,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("开始远控")
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            TextButton(
                                text = "最近连接",
                                onClick = { },
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                            )
                            Text(
                                "|",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.outline,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                            TextButton(
                                text = "收藏设备",
                                onClick = { },
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                            )
                        }
                    }
                }
            }
            item(key = "assist-tip") {
                Text(
                    "验证码由被控端「我的设备」页生成，5 分钟内有效。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                )
            }
        }
    }
}
