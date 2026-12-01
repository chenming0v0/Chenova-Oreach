// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** 在正式根外保留选择器注册；页面离开后由 owner 丢弃迟到结果。 */
@Composable
internal fun rememberAndroidScanTools(activity: ComponentActivity): AndroidScanTools {
    val scope = rememberCoroutineScope()
    val tools = remember(activity, scope) {
        AndroidScanTools(scope) { uri -> decodeScanImage(activity.contentResolver, uri) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), tools::imageSelected)
    SideEffect {
        tools.launchPicker = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    }
    DisposableEffect(activity, tools) {
        val observer = LifecycleEventObserver { _, _ ->
            tools.foreground(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        activity.lifecycle.addObserver(observer)
        tools.foreground(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        onDispose {
            activity.lifecycle.removeObserver(observer)
            tools.close()
        }
    }
    return tools
}
