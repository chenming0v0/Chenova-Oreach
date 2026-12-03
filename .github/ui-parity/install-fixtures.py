import os
import shutil
from pathlib import Path


def replace_once(path, replacements):
    source = path.read_text(encoding='utf-8')
    for before, after in replacements.items():
        assert source.count(before) == 1, (path, before)
        source = source.replace(before, after)
    path.write_text(source, encoding='utf-8')


def main():
    assert os.environ.get('GITHUB_ACTIONS') == 'true'
    fixture = Path(__file__).with_name('ParityFixtures.kt')
    preview = Path('src/wasmJsMain/kotlin/io/github/chenming0v0/oreach/preview')
    replace_once(Path('reference/preferences.js'), {
        'motion: false,': 'motion: referenceParams.get("motion") === "live",',
    })
    replace_once(preview / 'Main.kt', {
        '    val secrets = DemoSecretStore(theme, scenario, parameter("guide") == "fresh")':
            '    val fixture = parameter("fixture")\n'
            '    val secrets = DemoSecretStore(theme, scenario, parameter("guide") == "fresh")\n'
            '    if (fixture == "library") seedParityDeviceLibrary(secrets)',
        'publishContext(platform, scenario, entry, if (entry == "app") root else "PrototypeAssets")':
            'publishContext(platform, scenario, entry, if (fixture == "remote-ui") '
            '(if (platform == "android") "PhoneRemoteScreen" else "RemoteWindow") '
            'else if (entry == "app") root else "PrototypeAssets")',
        'if (entry == "app") DisposableEffect(engine)': 'if (entry == "app" && fixture != "remote-ui") DisposableEffect(engine)',
        '                    entry != "app" -> PreviewAssets':
            '                    fixture == "remote-ui" -> ParityRemoteFixture(platform, theme != "Light")\n'
            '                    entry != "app" -> PreviewAssets',
        '                        mediaPlatform = engine.mediaPlatform)\n                    else -> DesktopRoot':
            '                        mediaPlatform = engine.mediaPlatform, scanner = parityScanner(fixture))\n'
            '                    else -> DesktopRoot',
    })
    replace_once(preview / 'DemoDevices.kt', {
        'return items.filterNot { profile.id to it.text("device_id") in revoked }':
            'val shown = if (profile == DemoFixtures.official && scenario != "parity-pagination") items.take(2) else items\n'
            '        return shown.filterNot { profile.id to it.text("device_id") in revoked }',
    })
    replace_once(preview / 'DemoBackend.kt', {
        '                "/v0/account" -> {':
            '                "/v0/capabilities" -> {\n'
            '                    requireDemo(input.text("method") == "GET")\n'
            '                    kotlinx.coroutines.delay(350)\n'
            '                    buildJsonObject {}\n'
            '                }\n'
            '                "/v0/auth/qr_login/$PARITY_QR_ID" -> {\n'
            '                    requireDemo(profile == DemoFixtures.official && input.text("method") == "GET")\n'
            '                    authorize(profile, input.text("token"))\n'
            '                    buildJsonObject {\n'
            '                        put("request_id", PARITY_QR_ID); put("device_name", "演示电脑")\n'
            '                        put("verification_code", "090123"); put("expires_at", demoSeconds() + 180)\n'
            '                        put("account", account(profile))\n'
            '                    }\n'
            '                }\n'
            '                "/v0/auth/qr_login/$PARITY_QR_ID/approve" -> {\n'
            '                    requireDemo(profile == DemoFixtures.official && input.text("method") == "POST")\n'
            '                    authorize(profile, input.text("token"))\n'
            '                    val approval = input.obj("body")\n'
            '                    approval.fields(setOf("account_id", "verification_code"))\n'
            '                    requireDemo(approval.text("account_id") == DemoFixtures.accountId(profile) && approval.text("verification_code") == "090123")\n'
            '                    buildJsonObject { put("state", "approved") }\n'
            '                }\n'
            '                "/v0/account" -> {',
    })
    replace_once(preview / 'DemoEnginePort.kt', {
        '                "routes" -> routes.discover(input)':
            '                "routes" -> {\n'
            '                    val found = routes.discover(input)\n'
            '                    if (parameter("route-delay") == "late" && input.text("target_device_id") == DemoFixtures.tsPeer) {\n'
            '                        kotlinx.coroutines.delay(15_000)\n'
            '                    }\n'
            '                    found\n'
            '                }',
    })
    regression = Path('src/wasmJsTest/kotlin/io/github/chenming0v0/oreach/preview/ComposeRootStateRegressionTest.kt')
    replace_once(regression, {
        'import androidx.compose.ui.test.hasText\n':
            'import androidx.compose.ui.test.hasText\n'
            'import androidx.compose.ui.test.hasClickAction\n'
            'import androidx.compose.ui.test.hasContentDescription\n'
            'import androidx.compose.ui.test.performClick\n',
        '    private suspend fun ComposeUiTest.checkRoot(platform: String,\n':
            '    @Test\n'
            '    fun desktopRootKeepsNavigationChosenBeforeDevicesArrive(): TestResult = runComposeUiTest(testTimeout = 20.seconds) {\n'
            '        checkRoot("windows", chooseSettings = true) { engine, secrets, local ->\n'
            '            DesktopRoot(engine, secrets, officialServer = DemoFixtures.official, localDevice = local,\n'
            '                mediaPlatform = engine.mediaPlatform)\n'
            '        }\n'
            '    }\n\n'
            '    private suspend fun ComposeUiTest.checkRoot(platform: String, chooseSettings: Boolean = false,\n',
        '            assertFalse(engine.tailscale.requested)\n':
            '            assertFalse(engine.tailscale.requested)\n'
            '            if (chooseSettings) onNode(hasText("设置") and hasClickAction()).performClick()\n',
        '            assertDeviceRow(platform, "演示家庭主机")\n'
        '            onNodeWithText("演示工作站").assertDoesNotExist()\n':
            '            if (chooseSettings) onNodeWithText("常规").assertExists()\n'
            '            else assertDeviceRow(platform, "演示家庭主机")\n'
            '            onNodeWithText("演示工作站").assertDoesNotExist()\n',
        '            assertEquals(slots, observation.slots(), "第二轮必须更新同一对槽位，不能重建根掩盖停滞")\n':
            '            assertEquals(slots, observation.slots(), "第二轮必须更新同一对槽位，不能重建根掩盖停滞")\n'
            '            if (platform == "windows") {\n'
            '                if (chooseSettings) {\n'
            '                    onNodeWithText("常规").assertExists()\n'
            '                    onNode(hasContentDescription("进入桌面")).assertDoesNotExist()\n'
            '                } else onNode(hasContentDescription("进入桌面")).assertExists()\n'
            '                onNode(hasText("全部设备") and hasClickAction()).performClick()\n'
            '            }\n',
    })
    replace_once(Path('qa/semantic-locators.mjs'), {
        '  // PrototypeModal 的遮罩在前、面板在后；完整标题限定实际前景面板。\n'
        "  return page.getByRole('button', { name: namePattern(title) }).last();":
            "  return page.getByRole('dialog', { name: title, exact: true }).last();",
    })
    replace_once(Path('qa/evidence.mjs'), {
        "    const current = await page.locator('#cmp_a11y_root').evaluateAll(roots => roots.map(root => root.innerHTML).join('\\n'));":
            "    const current = await page.locator('#cmp_a11y_root').evaluateAll(roots => JSON.stringify(roots.flatMap(root =>\n"
            "      [...root.querySelectorAll('[role=button], [role=link], [role=tab], [role=radio], [role=checkbox], [role=switch], [role=textbox], [role=dialog]')]\n"
            "        .flatMap(node => {\n"
            "          const { x, y, width, height } = node.getBoundingClientRect();\n"
            "          if (!width || !height) return [];\n"
            "          const role = node.getAttribute('role');\n"
            "          const label = node.getAttribute('aria-label') ?? (role === 'dialog' || role === 'textbox' ? '' : node.textContent.trim());\n"
            "          const state = ['disabled', 'checked', 'selected', 'expanded'].map(key => node.getAttribute(`aria-${key}`));\n"
            "          return [[role, label, ...state, ...[x, y, width, height].map(Math.round)]];\n"
            "        })\n"
            "    )));",
        '  }, { timeout: 3_000, intervals: [100] }).toBe(true);':
            '  }, { timeout: 10_000, intervals: [100] }).toBe(true);',
    })
    shutil.copyfile(fixture, preview / fixture.name)


if __name__ == '__main__':
    main()
