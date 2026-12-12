#!/usr/bin/env python3
"""为匹配场景生成 WPF/HTML 并排图，并记录完整截图状态。"""

from __future__ import annotations

import argparse
import json
from pathlib import Path
from typing import Any

from PIL import Image, ImageDraw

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
BACKGROUND = (12, 14, 18)
LABEL_COLOR = (235, 238, 245)
LABEL_HEIGHT = 32
GUTTER = 16

def read_capture_manifest(path: Path) -> tuple[dict[str, dict[str, Any]], str | None]:
    if not path.is_file():
        return {}, "HTML 截图 manifest 不存在。"
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
        return {item["scene"]: item for item in payload.get("scenes", [])}, None
    except (OSError, json.JSONDecodeError, KeyError, TypeError) as error:
        return {}, f"HTML 截图 manifest 无法读取：{error}"


def image_info(path: Path) -> dict[str, Any]:
    if not path.is_file():
        return {"status": "missing", "file": path.name, "width": None, "height": None}
    try:
        with Image.open(path) as image:
            image.verify()
        with Image.open(path) as image:
            width, height = image.size
    except (OSError, ValueError) as error:
        return {
            "status": "failed",
            "file": path.name,
            "width": None,
            "height": None,
            "reason": f"PNG 无法读取：{error}",
        }
    return {
        "status": "captured",
        "file": path.name,
        "width": width,
        "height": height,
    }


def make_comparison(wpf_path: Path, html_path: Path, output_path: Path) -> tuple[int, int]:
    with Image.open(wpf_path) as source:
        wpf = source.convert("RGBA")
    with Image.open(html_path) as source:
        html = source.convert("RGBA")

    width = wpf.width + GUTTER + html.width
    height = LABEL_HEIGHT + max(wpf.height, html.height)
    canvas = Image.new("RGB", (width, height), BACKGROUND)
    draw = ImageDraw.Draw(canvas)
    draw.text((0, 8), f"WPF  {wpf.width}x{wpf.height}", fill=LABEL_COLOR)
    draw.text(
        (wpf.width + GUTTER, 8),
        f"HTML  {html.width}x{html.height}",
        fill=LABEL_COLOR,
    )
    canvas.paste(wpf, (0, LABEL_HEIGHT), wpf)
    canvas.paste(html, (wpf.width + GUTTER, LABEL_HEIGHT), html)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(output_path, format="PNG")
    return canvas.size


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--wpf", type=Path, required=True)
    parser.add_argument("--html", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    args.output.mkdir(parents=True, exist_ok=True)
    html_records, html_manifest_error = read_capture_manifest(args.html / "manifest.json")
    records: list[dict[str, Any]] = []
    for scene in SCENES:
        try:
            wpf = image_info(args.wpf / f"{scene}.png")
        except (OSError, ValueError) as error:
            wpf = {
                "status": "failed",
                "file": f"{scene}.png",
                "width": None,
                "height": None,
                "reason": f"PNG 检查失败：{error}",
            }
        html_record = html_records.get(scene)
        if html_record is None:
            html = {
                "status": "missing",
                "file": f"{scene}.png",
                "width": None,
                "height": None,
                "reason": html_manifest_error or "HTML 截图 manifest 中没有此场景记录。",
            }
        else:
            html_file = args.html / html_record.get("file", f"{scene}.png")
            html_details = image_info(html_file) if html_record.get("status") == "captured" else {}
            html = {
                "status": html_record.get("status", "missing"),
                "file": html_record.get("file", f"{scene}.png"),
                "width": html_details.get("width", html_record.get("width")),
                "height": html_details.get("height", html_record.get("height")),
            }
            if html_details.get("status") == "missing" or html_details.get("status") == "failed":
                html["status"] = html_details["status"]
                html["reason"] = html_details.get("reason", "HTML 截图文件不存在。")
            if html_record.get("reason"):
                html["reason"] = html_record["reason"]
            if html_record.get("missingImages"):
                html["missingImages"] = html_record["missingImages"]

        comparison: dict[str, Any]
        if html["status"] == "skipped":
            comparison = {
                "status": "skipped",
                "reason": html.get("reason", "HTML 场景已跳过。"),
            }
        elif wpf["status"] != "captured" or html["status"] != "captured":
            comparison = {
                "status": "missing",
                "reason": "两侧截图都存在时才生成并排图。",
            }
        else:
            path = args.output / f"{scene}.png"
            size = make_comparison(
                args.wpf / f"{scene}.png",
                args.html / html["file"],
                path,
            )
            comparison = {
                "status": "created",
                "file": path.name,
                "width": size[0],
                "height": size[1],
            }
        records.append(
            {"scene": scene, "wpf": wpf, "html": html, "comparison": comparison}
        )

    expected = {f"{scene}.png" for scene in SCENES}
    unexpected_wpf = sorted(
        path.name for path in args.wpf.glob("*.png") if path.name not in expected
    )
    manifest = {
        "scenes": records,
        "unexpectedWpfPngFiles": unexpected_wpf,
    }
    (args.output / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


if __name__ == "__main__":
    main()
