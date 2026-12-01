// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import io.github.chenming0v0.oreach.ui.scan.LocalScanTools

/** 相机与选图结果共用当前页面回调；结果仍由共享层预览确认。 */
@Composable
fun AndroidQrCamera(activity: ComponentActivity, modifier: Modifier, onResult: (String) -> Unit, onError: (String) -> Unit) {
    val latestResult by rememberUpdatedState(onResult)
    val latestError by rememberUpdatedState(onError)
    val tools = LocalScanTools.current as? AndroidScanTools ?: rememberAndroidScanTools(activity)
    val session = remember(tools) { ScanSession({ latestResult(it) }, { latestError(it) }) }
    DisposableEffect(tools, session) {
        tools.attach(session)
        onDispose { tools.detach(session) }
    }
    fun hasPermission() = ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember(activity) { mutableStateOf(hasPermission()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        if (!allowed) latestError("没有相机权限，允许后就能扫码，也可以从相册选择图片")
    }
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) granted = hasPermission()
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    val available = remember(activity) { activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    LaunchedEffect(activity) {
        if (available && !granted) permission.launch(Manifest.permission.CAMERA)
    }
    if (!available) {
        AndroidView(factory = { TextView(it).apply { text = "这台设备没有可用的摄像头，可以从相册选择图片" } }, modifier = modifier)
        return
    }
    if (!granted) {
        AndroidView(factory = { Button(it).apply {
            text = "允许使用相机"
            setOnClickListener { permission.launch(Manifest.permission.CAMERA) }
        } }, modifier = modifier)
        return
    }
    val camera = remember(activity) {
        BarcodeView(activity).apply {
            decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
            setUseTextureView(true)
            marginFraction = 0.05
        }
    }
    AndroidView(factory = { camera }, modifier = modifier)
    DisposableEffect(camera, activity, session) {
        val controller = AndroidScanCamera(camera, ::hasPermission,
            { activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
            { granted = false }, { tools.cameraResult(session, it) },
            { tools.cameraError(session, it) }, { tools.torchState(session, it) })
        tools.camera(session, controller)
        onDispose {
            tools.camera(session, null)
            controller.dispose()
        }
    }
}
