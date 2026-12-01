// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.view.inputmethod.InputMethodManager

/** 无障碍填字不保证软键盘可见；返回键可能直接结束测试 Activity。 */
internal fun CloudMediaUi.hideKeyboardWithoutLeavingActivity() {
    requireNotNull(scenario).onActivity { activity ->
        activity.getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        activity.currentFocus?.clearFocus()
    }
    device.waitForIdle()
    check(device.currentPackageName == context.packageName) {
        saveState()
        "收起输入法后测试页面不在前台"
    }
}
