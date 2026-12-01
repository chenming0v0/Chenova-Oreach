// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.view.MotionEvent
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import org.json.JSONObject
import java.io.File

internal object FormalSurfaceProbe {
    fun verify(ui: CloudMediaUi, view: AndroidMediaView, fixture: JSONObject, attempt: String): JSONObject {
        val context = FormalMediaEvidence.context(ui)
        val surface = view.surfaceView.holder.surface
        val id = FormalMediaEvidence.surface(ui)
        val owner = ui.app.media.authorizationForVerification()
        check(owner != null && id > 0 && surface.isValid)
        FormalMediaClientTest.touch(ui, view, fixture.getJSONArray("button"), MotionEvent.ACTION_DOWN)
        check(FormalMediaEvidence.inputFlag(ui, view, "held"))
        val down = FormalMediaEvidence.probe(ui, attempt, true)
        ui.formalUi.tap("操作", "panel_opened")
        ui.await("操作面板禁用并释放原生输入", 10_000) {
            var released = false
            ui.scenario!!.onActivity { released = FormalMediaEvidence.field(view.input, "held") == false &&
                FormalMediaEvidence.field(view.input, "connected") == false }
            val samples = ui.formalUi.snapshot().getJSONArray("surface_options")
            released && samples.length() > 0 && !samples.getJSONObject(samples.length() - 1).getBoolean("native_input")
        }
        val up = FormalMediaEvidence.probe(ui, attempt, false)
        val before = ui.app.media.state.value.presented
        ui.await("操作面板打开后继续呈现", 10_000) { ui.app.media.state.value.presented > before }
        var sameView = false
        ui.scenario!!.onActivity { sameView = RenderedMarker.media(it.window.decorView) === view }
        check(sameView && view.surfaceView.holder.surface === surface && surface.isValid)
        check(FormalMediaEvidence.surface(ui) == id && ui.app.media.objects.contains(id))
        check(ui.app.media.authorizationForVerification() == owner)
        check(FormalMediaEvidence.context(ui).toString() == context.toString())
        val bitmap = RenderedMarker.copy(view)
        try {
            check(RenderedMarker.decode(bitmap, fixture.getJSONArray("marker")).nonce == fixture.getString("nonce"))
            File(ui.evidence, "formal-panel-$attempt.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
        val result = JSONObject().put("context", context).put("down", down).put("released", up)
            .put("mapper_released", true).put("native_input_disabled", true).put("same_view", sameView)
            .put("same_surface", true).put("same_owner", true).put("surface_registered", true)
            .put("surface_id", id).put("presented_before", before).put("presented_after", ui.app.media.state.value.presented)
        ui.formalUi.tap("操作", "panel_closed")
        ui.await("操作面板收起后输入恢复", 10_000) { FormalMediaEvidence.inputFlag(ui, view, "connected") }
        result.put("input_restored", true)
        return result
    }
}
