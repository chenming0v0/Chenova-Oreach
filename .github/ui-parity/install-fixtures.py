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
    replace_once(preview / 'Main.kt', {
        '    val entry = parameter("entry")': '    val fixture = parameter("fixture")\n    val entry = parameter("entry")',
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
            '                "/v0/account" -> {',
    })
    shutil.copyfile(fixture, preview / fixture.name)


if __name__ == '__main__':
    main()
