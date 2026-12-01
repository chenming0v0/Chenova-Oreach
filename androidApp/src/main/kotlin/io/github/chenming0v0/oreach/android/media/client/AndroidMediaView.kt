// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.content.Context
import android.graphics.RectF
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout

/** 可直接嵌入 Compose AndroidView；按远端宽高居中布局，黑边不参与坐标映射。 */
class AndroidMediaView(
    context: Context,
    private val lifecycle: ClientSurfaceLifecycle,
    val input: ClientInputMapper,
) : FrameLayout(context), SurfaceHolder.Callback {
    val surfaceView = SurfaceView(context)
    private var remoteWidth = 1280
    private var remoteHeight = 720
    private var lastContent = RectF()
    private var geometryChanged = true
    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        isFocusable = true; isFocusableInTouchMode = true
        addView(surfaceView); surfaceView.holder.addCallback(this)
    }
    fun videoGeometry(width: Int, height: Int) {
        require(width in 1..32767 && height in 1..32767)
        if (remoteWidth == width && remoteHeight == height) return
        remoteWidth = width; remoteHeight = height; geometryChanged = true; requestLayout()
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val scale = minOf(width.toFloat() / remoteWidth, height.toFloat() / remoteHeight)
        val w = (remoteWidth * scale).toInt(); val h = (remoteHeight * scale).toInt()
        val x = (width - w) / 2; val y = (height - h) / 2
        surfaceView.layout(x, y, x + w, y + h)
        val content = RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
        if (content != lastContent || geometryChanged) {
            input.geometry(content, remoteWidth, remoteHeight); lastContent = content; geometryChanged = false
        }
    }
    override fun surfaceCreated(holder: SurfaceHolder) {
        lifecycle.created(holder.surface); input.focus(hasFocus() && hasWindowFocus())
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { /* 同一 Surface 按布局缩放。 */ }
    override fun surfaceDestroyed(holder: SurfaceHolder) { input.focus(false); lifecycle.destroyed() }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) requestFocus()
        return input.motion(event) || super.onTouchEvent(event)
    }
    override fun onGenericMotionEvent(event: MotionEvent) = input.motion(event) || super.onGenericMotionEvent(event)
    override fun dispatchKeyEvent(event: KeyEvent) = input.key(event) || super.dispatchKeyEvent(event)
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect); input.focus(gainFocus && hasWindowFocus())
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus); input.focus(hasWindowFocus && hasFocus())
    }
    override fun onCheckIsTextEditor() = input.textMode && input.capabilities.text
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!onCheckIsTextEditor()) return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (text == null) return false
                val accepted = text.isEmpty() || input.text(text)
                if (accepted) editable?.clear()
                return accepted
            }
            override fun finishComposingText(): Boolean {
                val text = editable?.toString().orEmpty()
                if (text.isNotEmpty() && !input.text(text)) return false
                editable?.clear(); return true
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength !in 0..32 || afterLength !in 0..32) return false
                if (!editable.isNullOrEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
                repeat(beforeLength) { if (!input.imeKey(KeyEvent.KEYCODE_DEL)) return false }
                repeat(afterLength) { if (!input.imeKey(KeyEvent.KEYCODE_FORWARD_DEL)) return false }
                return true
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.isPrintingKey && event.unicodeChar != 0) {
                    return event.action != KeyEvent.ACTION_DOWN || input.text(String(Character.toChars(event.unicodeChar)))
                }
                return input.key(event)
            }
        }
    }
}
