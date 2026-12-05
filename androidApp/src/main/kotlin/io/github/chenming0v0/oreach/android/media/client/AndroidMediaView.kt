// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.compose.ui.unit.IntRect
import kotlin.math.roundToInt

internal interface AndroidPointerCaptureDriver {
    fun supported(): Boolean
    fun request(view: View)
    fun release(view: View)
    fun hasCapture(view: View): Boolean
}

@SuppressLint("NewApi")
private object SystemPointerCaptureDriver : AndroidPointerCaptureDriver {
    override fun supported() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
    override fun request(view: View) { if (supported()) view.requestPointerCapture() }
    override fun release(view: View) { if (supported()) view.releasePointerCapture() }
    override fun hasCapture(view: View) = supported() && view.hasPointerCapture()
}

/** 可嵌入 Compose AndroidView；画面缩放只变换现有 SurfaceView，不重建媒体 Surface。 */
class AndroidMediaView internal constructor(
    context: Context,
    private val onMediaSurfaceCreated: (Surface) -> Unit,
    private val onMediaSurfaceDestroyed: () -> Unit,
    val input: ClientInputMapper,
    private val captureDriver: AndroidPointerCaptureDriver = SystemPointerCaptureDriver,
    private val captureState: (AndroidMediaView, Boolean?) -> Unit = { _, _ -> },
) : FrameLayout(context), SurfaceHolder.Callback {
    val surfaceView = SurfaceView(context)
    private var remoteWidth = 1280
    private var remoteHeight = 720
    private var inputWidth = 1280
    private var inputHeight = 720
    private var visibleVideoBounds: IntRect? = null
    internal var onVideoBoundsChanged: ((IntRect?) -> Unit)? = null
        set(value) {
            if (field === value) return
            field = value
            value?.invoke(visibleVideoBounds)
        }
    private var inputGeometryDirty = true
    private val viewport = VideoViewportTransform()
    private var avoidDisplayCutout = true
    private var horizontalOffsetPx = DEFAULT_VIDEO_HORIZONTAL_OFFSET_PX
    private var pinchZoomEnabled = false
    private val pointerZoom = PointerZoomGesture(viewport, ViewConfiguration.get(context).scaledTouchSlop) {
        applyViewport(releaseInput = false)
    }
    private var captureRequested = false
    private var captureAttempted = false
    private var captureFocusEligible = false
    private var directTextInput = false
    private var imeShowRequest = 0
    private var imeConnection: RemoteImeConnection? = null
    private var physicalKeyboardActive = false
    internal val nullPointerIcon: PointerIcon by lazy { PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL) }
    internal val defaultPointerIcon: PointerIcon by lazy { PointerIcon.getSystemIcon(context, PointerIcon.TYPE_DEFAULT) }

    constructor(context: Context, lifecycle: ClientSurfaceLifecycle, input: ClientInputMapper) :
        this(context, lifecycle::created, lifecycle::destroyed, input)

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        isFocusable = true; isFocusableInTouchMode = true
        clipChildren = true; clipToPadding = true
        addView(surfaceView); surfaceView.holder.addCallback(this)
    }

    fun videoGeometry(width: Int, height: Int, referenceWidth: Int = width, referenceHeight: Int = height) {
        require(width in 1..32767 && height in 1..32767 && referenceWidth in 1..32767 && referenceHeight in 1..32767)
        if (remoteWidth == width && remoteHeight == height && inputWidth == referenceWidth && inputHeight == referenceHeight) return
        remoteWidth = width; remoteHeight = height
        inputWidth = referenceWidth; inputHeight = referenceHeight
        inputGeometryDirty = true
        input.releaseAll(); requestLayout()
    }

    fun setDisplayOptions(mode: io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode, avoidCutout: Boolean,
        horizontalOffsetPx: Int = DEFAULT_VIDEO_HORIZONTAL_OFFSET_PX) {
        if (viewport.mode == mode && avoidDisplayCutout == avoidCutout && this.horizontalOffsetPx == horizontalOffsetPx) return
        viewport.mode = mode; avoidDisplayCutout = avoidCutout
        this.horizontalOffsetPx = horizontalOffsetPx
        pointerZoom.reset(); input.releaseAll(); viewport.reset(); requestLayout()
    }

    private fun updateSafeArea(): Boolean {
        val insets = if (avoidDisplayCutout) androidx.core.view.ViewCompat.getRootWindowInsets(this)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout()) else null
        val position = IntArray(2); getLocationInWindow(position)
        val left = maxOf(0, (insets?.left ?: 0) - position[0])
        val top = maxOf(0, (insets?.top ?: 0) - position[1])
        val right = maxOf(0, (insets?.right ?: 0) - (rootView.width - position[0] - width))
        val bottom = maxOf(0, (insets?.bottom ?: 0) - (rootView.height - position[1] - height))
        val (videoLeft, videoRight) = centeredVideoHorizontalInsets(left, right, horizontalOffsetPx)
        val changed = paddingLeft != videoLeft || paddingTop != top || paddingRight != videoRight || paddingBottom != bottom
        if (changed) setPadding(videoLeft, top, videoRight, bottom)
        return changed
    }

    fun setTouchMode(mode: ClientInputMapper.TouchMode, pinchZoom: Boolean) {
        input.touchMode = mode
        val enabled = mode == ClientInputMapper.TouchMode.TRACKPAD && pinchZoom
        if (pinchZoomEnabled == enabled) return
        pinchZoomEnabled = enabled
        pointerZoom.reset()
        input.releaseAll()
        if (!enabled) {
            viewport.reset()
            applyViewport(releaseInput = false)
        }
    }

    fun refreshPointerCaptureState() {
        if (!captureDriver.supported()) { applyLocalCursor(false); captureState(this, null); return }
        val actual = runCatching { captureDriver.hasCapture(this) }.getOrNull()
        if (actual == null) { input.releaseAll(); applyLocalCursor(false); captureState(this, null) } else reportCapture(actual)
    }

    fun setPointerCaptureRequested(enabled: Boolean) {
        if (captureRequested == enabled) return
        captureRequested = enabled
        captureAttempted = false
        if (enabled) reconcilePointerCapture() else releaseCapturedInput()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val safeAreaChanged = updateSafeArea()
        if (width <= paddingLeft + paddingRight || height <= paddingTop + paddingBottom) {
            visibleVideoBounds = null
            onVideoBoundsChanged?.invoke(null)
            return
        }
        val geometryChanged = viewport.configure(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom, remoteWidth, remoteHeight)
        val base = viewport.baseRect()
        if (!base.isEmpty) {
            surfaceView.layout(base.left.toInt() + paddingLeft, base.top.toInt() + paddingTop,
                base.right.toInt() + paddingLeft, base.bottom.toInt() + paddingTop)
            surfaceView.pivotX = (width - paddingLeft - paddingRight) / 2f - base.left
            surfaceView.pivotY = (height - paddingTop - paddingBottom) / 2f - base.top
            applyViewport(releaseInput = geometryChanged || safeAreaChanged)
        }
    }

    private fun applyViewport(releaseInput: Boolean) {
        val base = viewport.baseRect()
        if (base.isEmpty || width <= paddingLeft + paddingRight || height <= paddingTop + paddingBottom) return
        surfaceView.scaleX = viewport.zoom
        surfaceView.scaleY = viewport.zoom
        surfaceView.translationX = viewport.panX
        surfaceView.translationY = viewport.panY
        val displayed = viewport.displayRect().apply { offset(paddingLeft.toFloat(), paddingTop.toFloat()) }
        // 与触控逆映射共用实际画面坐标，缩放、黑边和挖孔都会反映到浮层位置。
        val visible = IntRect(
            displayed.left.roundToInt().coerceIn(paddingLeft, width - paddingRight),
            displayed.top.roundToInt().coerceIn(paddingTop, height - paddingBottom),
            displayed.right.roundToInt().coerceIn(paddingLeft, width - paddingRight),
            displayed.bottom.roundToInt().coerceIn(paddingTop, height - paddingBottom),
        )
        if (visibleVideoBounds != visible) {
            visibleVideoBounds = visible
            onVideoBoundsChanged?.invoke(visible)
        }
        if (releaseInput || inputGeometryDirty) {
            input.geometry(displayed, inputWidth, inputHeight)
            inputGeometryDirty = false
        } else input.transformedGeometry(displayed)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        onMediaSurfaceCreated(holder.surface)
        updateCaptureFocus(hasFocus() && hasWindowFocus())
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        pointerZoom.reset()
        input.focus(false)
        captureAttempted = false
        releaseCapturedInput()
        onMediaSurfaceDestroyed()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) requestFocus()
        if (!pinchZoomEnabled || event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
            return input.motion(event) || super.onTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pointerZoom.reset()
            cancelInputAndCapture()
        } else if (!pointerZoom.consumes(event, paddingLeft, paddingTop)) {
            input.motion(event)
        }
        return true
    }

    /** 实体键盘/手柄键直接进入正式输入通道；host未声明的键（如未开放的BACK）交回系统。 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        input.textKey(event) || input.key(event) || super.dispatchKeyEvent(event)

    internal fun setPhysicalKeyboardActive(enabled: Boolean) {
        if (physicalKeyboardActive == enabled) return
        physicalKeyboardActive = enabled
        if (enabled && !hasFocus()) requestFocus()
    }

    internal fun setDirectTextInput(enabled: Boolean, showRequest: Int = 0) {
        val value = enabled && input.capabilities.text
        val changed = directTextInput != value
        if (!changed && (!value || imeShowRequest == showRequest)) return
        directTextInput = value
        imeShowRequest = showRequest
        val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (changed) {
            imeConnection?.retire()
            imeConnection = null
            input.textMode = value
        }
        if (value) {
            requestFocus()
            // 同一个画面从非编辑态切入时，系统可能仍缓存着之前的空连接。
            if (changed) manager.restartInput(this)
            post {
                if (directTextInput && isAttachedToWindow && isFocused && hasWindowFocus()) manager.showSoftInput(this, 0)
            }
        } else if (isFocused && manager.isActive(this)) {
            manager.hideSoftInputFromWindow(windowToken, 0)
            manager.restartInput(this)
        }
    }

    /** 捕获期间隐藏本机指针，避免它叠在远端画面上；退出捕获立即恢复。 */
    private fun applyLocalCursor(captured: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        pointerIcon = if (captured) nullPointerIcon else defaultPointerIcon
    }

    private fun cancelInputAndCapture() {
        input.releaseAll()
        releaseCapturedInput()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && captureDriver.hasCapture(this)) return input.capturedPointer(event)
        return input.motion(event) || super.onGenericMotionEvent(event)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelInputAndCapture()
            return true
        }
        return input.capturedPointer(event)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onPointerCaptureChange(hasCapture: Boolean) {
        // 平台仍需处理捕获切换（子视图/焦点）；lint MissingSuperCall 要求保留父类实现。
        super.onPointerCaptureChange(hasCapture)
        reportCapture(hasCapture)
        if (!hasCapture) captureAttempted = true
    }

    private fun reportCapture(captured: Boolean) {
        input.pointerCaptureChanged(captured)
        applyLocalCursor(captured)
        captureState(this, captured)
    }

    private fun reconcilePointerCapture() {
        if (!captureDriver.supported()) { captureState(this, null); return }
        if (!captureRequested || !isAttachedToWindow || !hasFocus() || !hasWindowFocus() || captureAttempted) return
        captureAttempted = true
        try {
            captureDriver.request(this)
            reportCapture(captureDriver.hasCapture(this))
        } catch (_: Exception) {
            input.releaseAll()
            val actual = runCatching { captureDriver.hasCapture(this) }.getOrNull()
            if (actual == null) captureState(this, null) else reportCapture(actual)
        }
    }

    private fun releaseCapturedInput() {
        if (!captureDriver.supported()) {
            input.pointerCaptureChanged(false)
            applyLocalCursor(false)
            captureState(this, null)
            return
        }
        try {
            if (captureDriver.hasCapture(this)) captureDriver.release(this)
            reportCapture(captureDriver.hasCapture(this))
        } catch (_: Exception) {
            input.releaseAll()
            val actual = runCatching { captureDriver.hasCapture(this) }.getOrNull()
            if (actual == null) captureState(this, null) else reportCapture(actual)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val actual = if (captureDriver.supported()) runCatching { captureDriver.hasCapture(this) }.getOrNull() else null
        if (actual == null) captureState(this, null) else reportCapture(actual)
        updateCaptureFocus(hasFocus() && hasWindowFocus())
    }

    override fun onDetachedFromWindow() {
        imeConnection?.retire()
        imeConnection = null
        pointerZoom.reset()
        input.focus(false)
        captureFocusEligible = false
        releaseCapturedInput()
        applyLocalCursor(false)
        captureState(this, null)
        captureAttempted = false
        super.onDetachedFromWindow()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        updateCaptureFocus(gainFocus && hasWindowFocus())
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        updateCaptureFocus(hasWindowFocus && hasFocus())
    }

    private fun updateCaptureFocus(focused: Boolean) {
        input.focus(focused)
        if (focused) {
            if (!captureFocusEligible) captureAttempted = false
            captureFocusEligible = true
            reconcilePointerCapture()
        } else {
            pointerZoom.reset()
            captureFocusEligible = false
            releaseCapturedInput()
        }
    }

    override fun onCheckIsTextEditor() = input.textMode && input.capabilities.text

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!onCheckIsTextEditor()) return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        imeConnection?.retire()
        return RemoteImeConnection(this, input).also { imeConnection = it }
    }
}
