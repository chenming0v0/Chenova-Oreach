// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.chenming0v0.oreach.ui.scan.ScanTools
import io.github.chenming0v0.oreach.ui.scan.parseScanServerCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal interface ScanCameraControl {
    fun resume()
    fun pause()
    fun toggleTorch()
}

internal class ScanSession(val onResult: (String) -> Unit, val onError: (String) -> Unit) {
    var camera: ScanCameraControl? = null
    var awaitingConfirmation = false
}

/** 所有入口和回调均在主线程；系统选图的旧请求保留身份，直到对应回调被消费。 */
internal class AndroidScanTools(
    private val scope: CoroutineScope,
    private val decode: suspend (Uri) -> ScanImageResult,
) : ScanTools {
    override var torchOn by mutableStateOf(false)
        private set
    var launchPicker: () -> Unit = {}
    private var current: ScanSession? = null
    private var foreground = false
    private var pickerRequest: ScanSession? = null
    private var decoding: ScanSession? = null
    private var decodeJob: Job? = null
    private var pending: Pair<ScanSession, ScanImageResult>? = null

    fun attach(session: ScanSession) {
        current?.let(::detach)
        current = session
        syncCamera()
    }

    fun detach(session: ScanSession) {
        if (current !== session) return
        current = null
        session.camera?.pause()
        session.camera = null
        torchOn = false
        if (decoding === session) {
            decoding = null
            decodeJob?.cancel()
            decodeJob = null
        }
        pending = null
        // 不清除 pickerRequest，防止旧系统选择结果被当成新页面的选择。
    }

    fun camera(session: ScanSession, camera: ScanCameraControl?) {
        if (current !== session) return
        session.camera?.pause()
        session.camera = camera
        torchOn = false
        syncCamera()
    }

    fun foreground(resumed: Boolean) {
        foreground = resumed
        drainResult()
        syncCamera()
    }

    fun cameraResult(session: ScanSession, raw: String) {
        if (canScan(session)) deliver(session, raw)
    }

    fun cameraError(session: ScanSession, message: String) {
        if (current === session) session.onError(message)
    }

    fun torchState(session: ScanSession, enabled: Boolean) {
        if (current === session) torchOn = enabled && canScan(session)
    }

    override fun toggleTorch() {
        val session = current ?: return
        if (!canScan(session)) {
            session.onError("请返回扫码页面并等待图片识别完成后再使用手电筒")
            return
        }
        val camera = session.camera
        if (camera == null) session.onError("手电筒需要可用的相机和相机权限")
        else camera.toggleTorch()
    }

    override fun pickImage() {
        val session = current ?: return
        if (!foreground || session.awaitingConfirmation) return
        if (pickerRequest != null || decoding != null) {
            session.onError("正在选择或识别图片，请稍候")
            return
        }
        pickerRequest = session
        syncCamera()
        try {
            launchPicker()
        } catch (_: RuntimeException) {
            pickerRequest = null
            session.onError("无法打开系统图片选择器，请稍后重试")
            syncCamera()
        }
    }

    fun imageSelected(uri: Uri?) {
        val session = pickerRequest ?: return
        pickerRequest = null
        if (current !== session) {
            syncCamera()
            return
        }
        if (uri == null) {
            pending = session to ScanImageResult.Failure("已取消选择图片")
            drainResult()
            syncCamera()
            return
        }
        decoding = session
        decodeJob = scope.launch {
            val result = try {
                decode(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ScanImageResult.Failure("无法读取这张图片，请重新选择")
            }
            if (current === session && decoding === session) {
                decoding = null
                decodeJob = null
                pending = session to result
                drainResult()
                syncCamera()
            }
        }
    }

    private fun drainResult() {
        if (!foreground) return
        val (session, result) = pending ?: return
        pending = null
        if (current !== session) return
        when (result) {
            is ScanImageResult.Found -> deliver(session, result.raw)
            is ScanImageResult.Failure -> session.onError(result.message)
        }
    }

    private fun deliver(session: ScanSession, raw: String) {
        // 三参回调没有确认返回值；复用同一解析器，仅决定是否为结果预览停相机。
        session.awaitingConfirmation = runCatching { parseScanServerCode(raw) }.isSuccess
        if (session.awaitingConfirmation) syncCamera()
        session.onResult(raw)
    }

    private fun canScan(session: ScanSession) = current === session && foreground &&
        pickerRequest !== session && decoding !== session && pending?.first !== session && !session.awaitingConfirmation

    private fun syncCamera() {
        val session = current ?: return
        if (canScan(session)) session.camera?.resume()
        else {
            session.camera?.pause()
            torchOn = false
        }
    }

    fun close() {
        current?.let(::detach)
        launchPicker = {}
        pickerRequest = null
    }
}
