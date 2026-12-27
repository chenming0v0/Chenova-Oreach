// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.content.Context
import android.hardware.input.InputManager
import android.view.InputDevice

/** 监听会话所在手机的实体键盘，过滤虚拟输入法、音量键和手柄。 */
internal fun observePhysicalKeyboards(
    context: Context,
    input: ClientInputMapper,
    onChanged: (List<String>) -> Unit,
): () -> Unit {
    val manager = context.getSystemService(Context.INPUT_SERVICE) as InputManager
    fun refresh() {
        val names = manager.inputDeviceIds.map { id ->
            manager.getInputDevice(id)?.takeIf { device ->
                !device.isVirtual && device.supportsSource(InputDevice.SOURCE_KEYBOARD) &&
                    device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
            }?.name
        }
        onChanged(names.filterNotNull().distinct().sorted())
    }
    val listener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refresh()
        override fun onInputDeviceChanged(deviceId: Int) = refresh()
        override fun onInputDeviceRemoved(deviceId: Int) {
            input.deviceRemoved(deviceId)
            refresh()
        }
    }
    manager.registerInputDeviceListener(listener, null)
    refresh()
    return { manager.unregisterInputDeviceListener(listener) }
}
