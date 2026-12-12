#!/usr/bin/env python3
"""离线渲染 HTML 安装器原型并按固定场景导出窗口截图。"""

from __future__ import annotations

import argparse
import asyncio
import json
from pathlib import Path
from typing import Any

from PIL import Image
from playwright.async_api import async_playwright

SCENES = (
    "welcome",
    "configure",
    "progress",
    "complete",
    "upgrade",
    "maintenance",
    "uninstall",
    "license",
    "cancel",
    "error",
)
ERROR_SKIP_REASON = "原型没有错误页面或错误状态；按要求跳过，不伪造截图。"
VIEWPORT = {"width": 1120, "height": 740}
WINDOW_SIZE = {"width": 1080, "height": 700}

SCENE_SETUP = r"""(scene) => {
  const installPath = String.raw`C:\Program Files\ChenXi Remote`;
  state.path = installPath;
  document.getElementById('pathInput').value = installPath;
  document.getElementById('diskFree').textContent = '可用空间：124.6 GB';

  if (scene === 'welcome') {
    goStep(0);
  } else if (scene === 'configure') {
    goStep(1);
  } else if (scene === 'progress' || scene === 'cancel') {
    state.mode = 'install';
    state.running = true;
    state.timer = null;
    goStep(2);
    document.getElementById('procHeading').textContent = '正在安装 辰夕易达';
    document.getElementById('installSubtitle').textContent = AI_CREDITS.gpt.text;
    document.getElementById('activeAiBadge').textContent = 'GPT';
    document.getElementById('progTitle').textContent = '写入主程序与核心协议模块';
    document.getElementById('progPct').textContent = '50%';
    document.getElementById('progFill').style.width = '50%';
    document.querySelectorAll('#installCast .ic-item').forEach((item) => {
      item.classList.toggle('working', item.dataset.ai === 'gpt');
    });
    const log = document.getElementById('logBox');
    log.replaceChildren();
    [
      ['hi', '[MSI] Initializing Windows Installer session'],
      ['', `[EXTRACT] ${installPath}\\core\\chenxi_transport.dll`],
      ['hi', `[EXTRACT] ${installPath}\\ChenXiRemote.exe`],
    ].forEach(([kind, text]) => {
      const row = document.createElement('div');
      row.className = `log-line ${kind}`;
      row.textContent = text;
      log.appendChild(row);
    });
    if (scene === 'cancel') openExitModal(true);
  } else if (scene === 'complete') {
    state.running = false;
    goStep(3);
  } else if (scene === 'upgrade') {
    enterUpgradeMode();
  } else if (scene === 'maintenance' || scene === 'uninstall') {
    enterMaintMode();
    if (scene === 'uninstall') {
      document.querySelector('#maintGrid [data-action="uninstall"]').click();
    }
  } else if (scene === 'license') {
    goStep(0);
    document.getElementById('licenseModal').classList.add('show');
  }
}"""


async def wait_for_assets(page: Any) -> list[dict[str, str]]:
    await page.evaluate(
        """async () => {
          await document.fonts.ready;
          await Promise.all([...document.images].map((image) =>
            image.decode().catch(() => undefined)));
        }"""
    )
    return await page.locator("img").evaluate_all(
        "images => images.filter(image => !image.complete || image.naturalWidth === 0)"
        ".map(image => ({src: image.getAttribute('src') || '', alt: image.alt || ''}))"
    )


async def capture(
    prototype: Path, output: Path, release_notes_path: Path | None = None
) -> dict[str, Any]:
    release_notes = (
        json.loads(release_notes_path.read_text(encoding="utf-8"))
        if release_notes_path is not None
        else None
    )
    output.mkdir(parents=True, exist_ok=True)
    records: dict[str, dict[str, Any]] = {
        scene: {
            "scene": scene,
            "status": "skipped" if scene == "error" else "missing",
            "reason": ERROR_SKIP_REASON if scene == "error" else "尚未执行此截图场景。",
            "width": None,
            "height": None,
        }
        for scene in SCENES
    }
    blocked_external: list[str] = []

    manifest_path = output / "manifest.json"
    runtime_error: str | None = None
    try:
        await capture_scenes(prototype, output, records, blocked_external, release_notes)
    except Exception as error:
        runtime_error = str(error)
    finally:
        manifest = {
            "viewport": {**VIEWPORT, "deviceScaleFactor": 1},
            "windowCrop": {"selector": "#appWindow", **WINDOW_SIZE},
            "progressPercent": 50,
            "runtimeError": runtime_error,
            "releaseNotesSource": release_notes.get("source") if release_notes else None,
            "blockedExternalRequests": blocked_external,
            "scenes": list(records.values()),
        }
        manifest_path.write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
    failures = sum(record["status"] in {"failed", "missing"} for record in records.values())
    if runtime_error or failures:
        raise RuntimeError(
            f"HTML 截图未全部完成；详情见 {manifest_path}；运行错误：{runtime_error}"
        )
    return manifest


async def capture_scenes(
    prototype: Path,
    output: Path,
    records: dict[str, dict[str, Any]],
    blocked_external: list[str],
    release_notes: dict[str, Any] | None = None,
) -> None:
    async with async_playwright() as playwright:
        browser = await playwright.chromium.launch(headless=True)
        context = await browser.new_context(
            viewport=VIEWPORT,
            device_scale_factor=1,
            reduced_motion="reduce",
            offline=True,
            locale="zh-CN",
            service_workers="block",
        )

        async def keep_local_and_block_network(route: Any) -> None:
            url = route.request.url
            if url.startswith(("file:", "data:", "blob:", "about:")):
                await route.continue_()
            else:
                blocked_external.append(url)
                await route.abort()

        await context.route("**/*", keep_local_and_block_network)
        for scene in SCENES:
            if scene == "error":
                continue

            page = await context.new_page()
            try:
                await page.goto(prototype.as_uri(), wait_until="load")
                await page.add_style_tag(
                    content=(
                        "*,*::before,*::after{animation:none!important;"
                        "transition:none!important;scroll-behavior:auto!important;"
                        "caret-color:transparent!important}"
                    )
                )
                await page.evaluate(SCENE_SETUP, scene)
                if release_notes is not None:
                    await page.evaluate(
                        """notes => {
                          const renderInline = (target, markdown) => {
                            const text = String(markdown || '');
                            const pattern = /`([^`]+)`/g;
                            let cursor = 0;
                            let match;
                            while ((match = pattern.exec(text)) !== null) {
                              if (match.index > cursor) {
                                target.append(document.createTextNode(text.slice(cursor, match.index)));
                              }
                              const code = document.createElement('code');
                              code.textContent = match[1];
                              target.append(code);
                              cursor = pattern.lastIndex;
                            }
                            if (cursor < text.length) {
                              target.append(document.createTextNode(text.slice(cursor)));
                            }
                          };
                          const source = document.getElementById('changelogSource');
                          const summary = document.getElementById('changelogSummary');
                          const list = document.getElementById('changelogList');
                          source.textContent = notes.source || '';
                          summary.replaceChildren();
                          renderInline(summary, notes.summary);
                          summary.hidden = !notes.summary;
                          list.replaceChildren();
                          for (const change of notes.changes || []) {
                            const item = document.createElement('li');
                            renderInline(item, change);
                            list.append(item);
                          }
                        }""",
                        release_notes,
                    )
                missing_images = await wait_for_assets(page)

                window = page.locator("#appWindow")
                bounds = await window.bounding_box()
                if bounds is None:
                    raise RuntimeError("找不到可见的 #appWindow 截图区域")
                actual_size = {
                    "width": round(bounds["width"]),
                    "height": round(bounds["height"]),
                }
                if actual_size != WINDOW_SIZE:
                    raise RuntimeError(
                        f"窗口裁剪尺寸应为 {WINDOW_SIZE}，实际为 {actual_size}"
                    )

                image_path = output / f"{scene}.png"
                await window.screenshot(
                    path=str(image_path), animations="disabled", scale="css"
                )
                with Image.open(image_path) as image:
                    width, height = image.size
                records[scene] = {
                    "scene": scene,
                    "status": "captured",
                    "file": image_path.name,
                    "width": width,
                    "height": height,
                    "assetStatus": "missing" if missing_images else "complete",
                    "missingImages": missing_images,
                }
            except Exception as error:  # 失败信息进入 manifest，便于 artifact 排查。
                records[scene] = {
                    "scene": scene,
                    "status": "failed",
                    "reason": str(error),
                    "width": None,
                    "height": None,
                }
            finally:
                await page.close()

        await context.close()
        await browser.close()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prototype", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--release-notes", type=Path)
    args = parser.parse_args()
    if args.release_notes is not None and not args.release_notes.is_file():
        parser.error(f"Release Notes 文件不存在：{args.release_notes}")
    if not args.prototype.is_file():
        parser.error(f"原型文件不存在：{args.prototype}")
    asyncio.run(capture(
        args.prototype.resolve(), args.output.resolve(),
        args.release_notes.resolve() if args.release_notes else None,
    ))


if __name__ == "__main__":
    main()
