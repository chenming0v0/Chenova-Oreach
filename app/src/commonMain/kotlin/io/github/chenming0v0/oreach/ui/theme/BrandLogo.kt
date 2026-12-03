// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.resources.oreach_logo_brand
import org.jetbrains.compose.resources.painterResource

/**
 * 品牌图标。资源访问器在 app 模块内为 internal，
 * 桌面壳等下游模块通过此公共入口取用，避免依赖生成代码的可见性。
 */
@Composable
fun oreachBrandLogoPainter(): Painter = painterResource(Res.drawable.oreach_logo_brand)
