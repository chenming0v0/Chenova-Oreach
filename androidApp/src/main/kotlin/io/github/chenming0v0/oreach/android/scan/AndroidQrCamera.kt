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
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.DefaultDecoderFactory

/** 相机仅随扫描页面和前台生命周期运行；识别结果交共享层预览确认。 */
@Composable
fun AndroidQrCamera(activity: ComponentActivity, modifier: Modifier, onResult: (String) -> Unit, onError: (String) -> Unit) {
    val latestResult by rememberUpdatedState(onResult)
    val latestError by rememberUpdatedState(onError)
    var granted by remember(activity) { mutableStateOf(
        ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    ) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        if (!allowed) latestError("没有相机权限，允许后就能扫码")
    }
    val available = remember(activity) { activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    LaunchedEffect(activity) {
        if (available && !granted) permission.launch(Manifest.permission.CAMERA)
    }
    if (!available) {
        AndroidView(factory = { TextView(it).apply { text = "这台设备没有可用的摄像头" } }, modifier = modifier)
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
    DisposableEffect(camera, activity) {
        var active = true
        var running = false
        camera.addStateListener(object : CameraPreview.StateListener {
            override fun previewSized() = Unit
            override fun previewStarted() = Unit
            override fun previewStopped() = Unit
            override fun cameraClosed() = Unit
            override fun cameraError(error: Exception) {
                if (active) latestError("相机启动失败，请返回后重试或检查相机占用")
            }
        })
        camera.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult) {
                if (active && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    result.text?.let(latestResult)
                }
            }
        })
        fun start() {
            if (active && !running) {
                try { camera.resume(); running = true }
                catch (_: Exception) { latestError("无法打开相机，请检查相机权限") }
            }
        }
        fun stop() { if (running) { camera.pause(); running = false } }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> start()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stop()
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(observer)
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) start()
        onDispose {
            active = false
            activity.lifecycle.removeObserver(observer)
            camera.stopDecoding()
            stop()
        }
    }
}
