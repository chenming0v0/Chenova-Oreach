// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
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
import androidx.compose.ui.graphics.toAndroidRectF
import androidx.compose.ui.unit.IntOffset
import io.github.chenming0v0.oreach.android.media.client.concealment.GapRenderer
import io.github.chenming0v0.oreach.ui.session.PhoneOverlayInsets
import io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode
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
    private val cursorPainter = CursorPainter(resources.displayMetrics.density)
    private val cursorFrame = RectF()
    private var gapRenderer: GapRenderer? = null
    private var mediaSurfaceReady = false
    private var remoteWidth = 1280
    private var remoteHeight = 720
    private var inputWidth = 1280
    private var inputHeight = 720
    private var safeTopLeft = IntOffset.Zero
    private var overlayInsets = PhoneOverlayInsets()
    internal var onOverlayInsetsChanged: ((PhoneOverlayInsets) -> Unit)? = null
        set(value) {
            if (field === value) return
            field = value
            value?.invoke(overlayInsets)
        }
    private var inputGeometryDirty = true
    private val viewport = VideoViewportTransform()
    private var avoidDisplayCutout = false
    private var fitCenterOffsetPx = 0f
    private var pinchZoomEnabled = false
    private var keyboardBottomInsetPx = 0
    private val cursorFollowMargin get() = 32f * resources.displayMetrics.density

    private val viewportRebound = PointerViewportRebound(viewport,
        restingPanY = { viewport.keyboardRestingPanY(input.cursor.y, cursorFollowMargin) },
    ) { applyViewport(releaseInput = false) }
    private val pointerZoom = PointerZoomGesture(viewport, ViewConfiguration.get(context).scaledTouchSlop,
        finishViewport = viewportRebound::start) {
        applyPointerViewport()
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
        input.cursor.onChange = { postInvalidateOnAnimation() }
        input.onTrackpadCursorMoved = { if (pinchZoomEnabled) followCursor() }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val saved = canvas.save()
        canvas.clipRect(paddingLeft, paddingTop, width - paddingRight, height - paddingBottom)
        cursorPainter.draw(canvas, cursorFrame, input.cursor)
        canvas.restoreToCount(saved)
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
        if (input.hidesSystemPointer(event.getX(pointerIndex), event.getY(pointerIndex))) return nullPointerIcon
        return super.onResolvePointerIcon(event, pointerIndex)
    }

    fun videoGeometry(width: Int, height: Int, referenceWidth: Int = width, referenceHeight: Int = height) {
        require(width in 1..32767 && height in 1..32767 && referenceWidth in 1..32767 && referenceHeight in 1..32767)
        if (remoteWidth == width && remoteHeight == height && inputWidth == referenceWidth && inputHeight == referenceHeight) return
        remoteWidth = width; remoteHeight = height
        inputWidth = referenceWidth; inputHeight = referenceHeight
        inputGeometryDirty = true
        resetPointerGesture()
        input.releaseAll(); requestLayout()
    }

    fun setDisplayOptions(mode: RemoteDisplayMode, avoidCutout: Boolean, fitCenterOffsetPx: Float = 0f) {
        val resetView = viewport.mode != mode || avoidDisplayCutout != avoidCutout
        if (!resetView && this.fitCenterOffsetPx == fitCenterOffsetPx) return
        viewport.mode = mode
        avoidDisplayCutout = avoidCutout
        this.fitCenterOffsetPx = fitCenterOffsetPx
        if (resetView) viewport.reset()
        resetPointerGesture()
        input.releaseAll()
        requestLayout()
    }

    private fun updateSafeArea(): Boolean {
        val insets = if (avoidDisplayCutout) androidx.core.view.ViewCompat.getRootWindowInsets(this)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout()) else null
        val position = IntArray(2); getLocationInWindow(position)
        val left = maxOf(0, (insets?.left ?: 0) - position[0])
        val top = maxOf(0, (insets?.top ?: 0) - position[1])
        val right = maxOf(0, (insets?.right ?: 0) - (rootView.width - position[0] - width))
        val bottom = maxOf(0, (insets?.bottom ?: 0) - (rootView.height - position[1] - height))
        safeTopLeft = IntOffset(left, top)
        // 关闭挖孔屏适配时，各显示模式都使用完整宽度，不再附加居中偏移所需的留白。
        val (videoLeft, videoRight) = if (!avoidDisplayCutout || viewport.mode == RemoteDisplayMode.FIT) {
            left to right
        } else {
            centeredVideoHorizontalInsets(left, right)
        }
        val changed = paddingLeft != videoLeft || paddingTop != top || paddingRight != videoRight || paddingBottom != bottom
        if (changed) setPadding(videoLeft, top, videoRight, bottom)
        return changed
    }

    fun setTouchMode(mode: ClientInputMapper.TouchMode, pinchZoom: Boolean) {
        input.touchMode = mode
        val enabled = mode == ClientInputMapper.TouchMode.TRACKPAD && pinchZoom
        if (pinchZoomEnabled == enabled) return
        pinchZoomEnabled = enabled
        resetPointerGesture()
        input.releaseAll()
        if (!enabled) {
            viewport.reset()
            applyViewport(releaseInput = false)
        }
        input.showTrackpadCursor()
        updateKeyboardViewport()
    }

    fun setKeyboardBottomInset(heightPx: Int) {
        keyboardBottomInsetPx = heightPx
        updateKeyboardViewport()
    }

    private fun updateKeyboardViewport() {
        val reserve = if (pinchZoomEnabled && keyboardBottomInsetPx > 0)
            (keyboardBottomInsetPx - paddingBottom).coerceAtLeast(0) + 24f * resources.displayMetrics.density else 0f
        if (!viewport.setBottomInset(reserve)) return
        viewportRebound.cancel()
        if (viewport.bottomInset > 0f) followCursor()
        viewportRebound.settleBounds()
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
        val safeWidth = width - paddingLeft - paddingRight
        val safeHeight = height - paddingTop - paddingBottom
        if (safeWidth <= 0 || safeHeight <= 0) {
            publishOverlayInsets(0)
            return
        }
        // 自适应以工具条外的屏幕中心为基准，再换算到避让挖孔后的局部坐标。
        val fit = viewport.mode == RemoteDisplayMode.FIT
        val centerX = if (fit) width / 2f + fitCenterOffsetPx - paddingLeft else safeWidth / 2f
        val geometryChanged = viewport.configure(safeWidth, safeHeight, remoteWidth, remoteHeight,
            centerX = centerX, fitToHeight = fit && fitCenterOffsetPx != 0f)
        if (geometryChanged || safeAreaChanged) resetPointerGesture()
        val base = viewport.base
        if (!base.isEmpty) {
            surfaceView.layout(base.left.toInt() + paddingLeft, base.top.toInt() + paddingTop,
                base.right.toInt() + paddingLeft, base.bottom.toInt() + paddingTop)
            surfaceView.pivotX = base.width / 2f
            surfaceView.pivotY = base.height / 2f
            applyViewport(releaseInput = geometryChanged || safeAreaChanged)
            updateKeyboardViewport()
            if (viewport.bottomInset > 0f && (geometryChanged || safeAreaChanged)) followCursor()
        }
    }

    private fun applyViewport(releaseInput: Boolean) {
        val base = viewport.base
        if (base.isEmpty || width <= paddingLeft + paddingRight || height <= paddingTop + paddingBottom) return
        surfaceView.scaleX = viewport.zoom
        surfaceView.scaleY = viewport.zoom
        surfaceView.translationX = viewport.panX
        surfaceView.translationY = viewport.panY
        val displayed = viewport.displayRect().toAndroidRectF().apply { offset(paddingLeft.toFloat(), paddingTop.toFloat()) }
        cursorFrame.set(displayed)
        if (input.cursor.visible) postInvalidateOnAnimation()
        publishOverlayInsets(displayed.left.roundToInt().coerceIn(paddingLeft, width - paddingRight))
        if (releaseInput || inputGeometryDirty) {
            input.geometry(displayed, inputWidth, inputHeight, remoteWidth, remoteHeight)
            inputGeometryDirty = false
        } else input.transformedGeometry(displayed)
    }

    private fun resetPointerGesture() {
        pointerZoom.reset()
        viewportRebound.cancel()
        viewportRebound.finish()
    }

    private fun applyPointerViewport() {
        val cursor = input.cursor
        if (!cursor.visible) { applyViewport(releaseInput = false); return }
        val x = cursor.screenX(cursorFrame.left, cursorFrame.width())
        val y = cursor.screenY(cursorFrame.top, cursorFrame.height())
        viewport.containCursorAt(x - paddingLeft, y - paddingTop, cursor.bounds)
        applyViewport(releaseInput = false)
        input.restoreCursorPosition(x, y)
    }

    private fun followCursor() {
        // 挖孔、工具条、键盘与底部留白都不计入可见区，鼠标在键盘上方提前触发跟随。
        val visible = androidx.compose.ui.geometry.Rect(
            maxOf(paddingLeft.toFloat(), 2f * fitCenterOffsetPx) - paddingLeft,
            0f,
            minOf((width - paddingRight).toFloat(), width + 2f * fitCenterOffsetPx) - paddingLeft,
            height - paddingTop - paddingBottom - viewport.bottomInset,
        )
        if (viewport.followCursor(input.cursor.x, input.cursor.y, visible, cursorFollowMargin)) {
            viewportRebound.cancel()
            applyViewport(releaseInput = false)
        }
    }

    private fun publishOverlayInsets(leftGutterPx: Int) {
        val next = PhoneOverlayInsets(safeTopLeft, leftGutterPx)
        if (overlayInsets == next) return
        overlayInsets = next
        onOverlayInsetsChanged?.invoke(next)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        gapRenderer = GapRenderer(context, holder.surface) { renderer ->
            if (gapRenderer === renderer && holder.surface.isValid) {
                mediaSurfaceReady = true
                onMediaSurfaceCreated(holder.surface)
            }
        }.also { it.start() }
        updateCaptureFocus(hasFocus() && hasWindowFocus())
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { gapRenderer?.resized() }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (mediaSurfaceReady) onMediaSurfaceDestroyed()
        mediaSurfaceReady = false
        gapRenderer?.close()
        gapRenderer = null
        resetPointerGesture()
        input.focus(false)
        captureAttempted = false
        releaseCapturedInput()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            viewportRebound.finish()
            requestFocus()
        }
        if (!pinchZoomEnabled || event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
            return input.motion(event) || super.onTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pointerZoom.consumes(event, paddingLeft, paddingTop)
            cancelInputAndCapture()
        } else if (!pointerZoom.consumes(event, paddingLeft, paddingTop)) {
            input.motion(event)
        }
        return true
    }

    /** 实体键盘/手柄键直接进入正式输入通道；host未声明的键（如未开放的BACK）交回系统。 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if ((physicalKeyboardActive || directTextInput) && (input.textKey(event) || input.key(event))) return true
        return super.dispatchKeyEvent(event)
    }

    internal fun setPhysicalKeyboardActive(enabled: Boolean) {
        if (physicalKeyboardActive == enabled) return
        physicalKeyboardActive = enabled
        if (enabled) {
            if (!hasFocus()) requestFocus()
        } else {
            input.releaseAll()
            input.showTrackpadCursor()
        }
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
            // 切换输入法会释放按键；恢复原鼠标落点，供键盘避让继续使用。
            input.showTrackpadCursor()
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
        resetPointerGesture()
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
            resetPointerGesture()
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
