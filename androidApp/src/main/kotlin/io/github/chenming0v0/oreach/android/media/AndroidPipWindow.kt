// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import java.lang.ref.WeakReference

/** 每个 Activity 使用独立实例；旧窗口的回调不能匹配新窗口。 */
internal interface PipWindow {
    val supported: Boolean
    val usable: Boolean
    val inPip: Boolean
    fun contains(view: android.view.View): Boolean
    fun enter(width: Int, height: Int): Boolean
    fun finish()
}

internal class AndroidPipWindow(activity: ComponentActivity) : PipWindow {
    private val reference = WeakReference(activity)
    override val supported: Boolean get() = Build.VERSION.SDK_INT >= 26 &&
        reference.get()?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) == true
    override val usable: Boolean get() = reference.get()?.let {
        !it.isFinishing && !it.isDestroyed && it.hasWindowFocus() && it.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    } == true
    override val inPip: Boolean get() = Build.VERSION.SDK_INT >= 26 && reference.get()?.isInPictureInPictureMode == true

    override fun contains(view: android.view.View) = reference.get()?.window?.decorView === view.rootView
    override fun enter(width: Int, height: Int): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !supported || !usable) return false
        val activity = reference.get() ?: return false
        val (numerator, denominator) = pipAspectRatio(width, height)
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(numerator, denominator))
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(false)
        return activity.enterPictureInPictureMode(builder.build())
    }
    override fun finish() { reference.get()?.finish() }
}

/** 普通系统 PiP 的宽高比范围为 [1 / 2.39, 2.39]，不请求 expanded PiP。 */
internal fun pipAspectRatio(width: Int, height: Int): Pair<Int, Int> {
    require(width in 1..32767 && height in 1..32767)
    return when {
        width.toLong() * 100 > height.toLong() * 239 -> 239 to 100
        height.toLong() * 100 > width.toLong() * 239 -> 100 to 239
        else -> width to height
    }
}
