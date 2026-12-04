# SPDX-License-Identifier: AGPL-3.0-only
"""离屏回收合同：Android UI 重建只回收自身媒体会话，不得断开 Application 持有的控制面会话。"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[4]
PORT = ROOT / 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/AndroidMediaPort.kt'


def detach_body():
    text = PORT.read_text(encoding='utf-8')
    start = text.index('override fun onUiDetached')
    end = text.index('fun attachWindow', start)
    return text[start:end]


class UiDetachContractTest(unittest.TestCase):
    def test_detach_without_media_owner_leaves_control_session_untouched(self):
        body = detach_body()
        guard = re.search(r'if \(current == null\) return', body)
        self.assertIsNotNone(guard, '没有媒体授权时必须直接返回，不能断开 SessionController 的监听/握手')
        disconnect = body.index('native.request("disconnect"')
        self.assertLess(guard.start(), disconnect, '控制面 disconnect 必须位于无媒体早退之后')

    def test_detach_with_media_still_disconnects_and_releases(self):
        body = detach_body()
        for token in ('interrupt(current)', 'native.request("disconnect", "{}")', 'releaseOwner(held)'):
            self.assertIn(token, body)


if __name__ == '__main__':
    unittest.main()
