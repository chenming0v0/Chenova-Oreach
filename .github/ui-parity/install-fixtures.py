import os
import shutil
from pathlib import Path


def main():
    assert os.environ.get('GITHUB_ACTIONS') == 'true'
    fixture = Path(__file__).with_name('ParityFixtures.kt')
    preview = Path('src/wasmJsMain/kotlin/io/github/chenming0v0/oreach/preview')
    entry = preview / 'Main.kt'
    source = entry.read_text(encoding='utf-8')
    replacements = {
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
    }
    for before, after in replacements.items():
        assert source.count(before) == 1, before
        source = source.replace(before, after)
    entry.write_text(source, encoding='utf-8')
    shutil.copyfile(fixture, preview / fixture.name)


if __name__ == '__main__':
    main()
