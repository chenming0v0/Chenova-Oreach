// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.app.Activity
import android.content.Context
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle

/** 在 Activity 创建时登记 launcher；request 必须来自可见页面的明确操作。 */
class ProjectionConsent(
    private val activity: ComponentActivity,
    private val callbacks: ProjectionService.Callbacks,
    private val callbacksForRequest: () -> ProjectionService.Callbacks = { callbacks },
) {
    private var pending: ProjectionService.Callbacks? = null
    private var inFlight = false
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        inFlight = false
        val owner = pending
        if (owner != null) {
            pending = null
            val data = result.data
            if (result.resultCode != Activity.RESULT_OK || data == null) {
                owner.onFailure("permission_denied", "录屏授权被拒绝")
            } else {
                ProjectionService.startApproved(activity, result.resultCode, data, owner)
            }
        }
    }

    fun cancel() { pending = null }

    fun request(owner: ProjectionService.Callbacks = callbacksForRequest()) {
        check(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { "录屏授权必须从可见 Activity 发起" }
        check(!inFlight) { "busy: 请先关闭上一录屏授权窗口" }
        val manager = activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else manager.createScreenCaptureIntent()
        pending = owner
        inFlight = true
        try { launcher.launch(intent) } catch (error: RuntimeException) {
            pending = null
            inFlight = false
            owner.onFailure("permission_required", "无法打开系统录屏授权")
        }
    }
}
