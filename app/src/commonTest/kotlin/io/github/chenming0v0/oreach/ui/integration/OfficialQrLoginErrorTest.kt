// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import kotlin.test.Test
import kotlin.test.assertEquals

class OfficialQrLoginErrorTest {
    @Test
    fun nativeNotFoundUsesQrSpecificMessage() {
        val error = IllegalStateException("not_found: 控制面请求失败（HTTP 404，not_found）")

        assertEquals(
            "官方服务器暂未提供此扫码请求，请重新生成二维码或使用密码登录。",
            officialQrError(error),
        )
    }

    @Test
    fun nativeExpiredChallengeUsesQrSpecificMessage() {
        val error = IllegalStateException("challenge_expired: 控制面请求失败（HTTP 410，challenge_expired）")

        assertEquals(
            "扫码请求已过期或已使用，请在电脑上重新生成。",
            officialQrError(error),
        )
    }
}
