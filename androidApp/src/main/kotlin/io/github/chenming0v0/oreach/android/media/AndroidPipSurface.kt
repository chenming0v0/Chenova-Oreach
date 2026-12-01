// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import io.github.chenming0v0.oreach.domain.MediaAuthorization
import java.lang.ref.WeakReference

internal interface PipSurface {
    fun available(session: PipSession, window: PipWindow): Boolean
    fun releaseInput()
}

/** 只借用当前 AndroidView，绝不创建、转移或注销媒体 Surface。 */
internal class AndroidPipSurface : PipSurface {
    private var owner: Any? = null
    private var authorization: MediaAuthorization? = null
    private var view: WeakReference<AndroidMediaView>? = null

    fun bind(auth: MediaAuthorization, candidate: Any, value: AndroidMediaView) {
        authorization = auth; owner = candidate; view = WeakReference(value)
    }
    fun unbind(candidate: Any) {
        if (owner !== candidate) return
        releaseInput()
        owner = null; authorization = null; view = null
    }
    override fun available(session: PipSession, window: PipWindow): Boolean {
        val current = view?.get() ?: return false
        return authorization == session.authorization && current.isAttachedToWindow &&
            current.surfaceView.holder.surface.isValid && window.contains(current)
    }
    override fun releaseInput() {
        view?.get()?.let {
            it.input.session(0, 0, false)
            it.setPointerCaptureRequested(false)
        }
    }
}
