"""Local-only screen capture and Tesseract OCR reconnect detection."""

import base64
import io
import os
import re
import struct
import subprocess
import sys
import time
import unicodedata
from pathlib import Path

from autorejoin.config import validate_package

TESSDATA_FILE = Path(__file__).resolve().parent.parent / "vie.traineddata"


def locate(words, width, height, titles_only=False):
    """Locate disconnect dialog and single Reconnect button coordinates."""
    titles, buttons = [], []
    for i, (_, x, y, w, h) in enumerate(words):
        text = ""
        right = x
        for token, a, b, c, d in words[i : i + 4]:
            if abs(b + d / 2 - y - h / 2) > h * 0.65 or not -h <= a - right <= 2 * h:
                break
            right = a + c
            text += re.sub(
                "[^a-z0-9]",
                "",
                unicodedata.normalize("NFD", token.lower().replace("đ", "d")),
            )
            cx, cy = (x + right) // 2, y + h // 2
            if not (0.12 * width < cx < 0.88 * width and 0.08 * height < cy < 0.94 * height):
                continue
            if text in (
                "disconnected",
                "matketnoi",
                "bidisconnect",
                "loiketnoi",
                "lostconnection",
                "errorcode277",
                "errorcode279",
            ):
                titles.append(cy)
            if text in ("reconnect", "ketnoilai"):
                buttons.append((cx, cy))
                break
    if titles_only:
        return bool(titles)
    if len(buttons) == 1 and any(t + height * 0.035 < buttons[0][1] for t in titles):
        return buttons[0]


def confirm(first, second):
    """Verify two consecutive OCR hits agree within 12px."""
    return bool(
        first and second and max(abs(a - b) for a, b in zip(first, second)) <= 12
    )


def parse_tsv(data):
    """Parse Tesseract TSV output into (word, x, y, w, h) tuples."""
    words = []
    for line in data.splitlines():
        fields = line.split("\t", 11)
        if len(fields) == 12 and fields[0] == "5" and float(fields[10]) >= 35:
            words.append((fields[11], *map(int, fields[6:10])))
    return words


def scan(run, guard):
    """Capture screen via Android shell and run OCR to find Reconnect button."""
    raw = run(guard + " && screencap -p | base64")
    if not raw.strip():
        return None
    png = base64.b64decode(raw)
    if not png.startswith(b"\x89PNG\r\n\x1a\n"):
        raise ValueError("screencap")
    width, height = struct.unpack(">II", png[16:24])
    lang = (
        ["--tessdata-dir", str(TESSDATA_FILE.parent), "-l", "vie"]
        if TESSDATA_FILE.is_file()
        else ["-l", "eng"]
    )

    def read(frame):
        tsv = (
            subprocess.run(
                [
                    "tesseract",
                    "stdin",
                    "stdout",
                    *lang,
                    "--psm",
                    "11",
                    "-c",
                    "tessedit_create_tsv=1",
                ],
                input=frame,
                capture_output=True,
                check=True,
                timeout=18,
            )
            .stdout.decode("utf8", "replace")
        )
        return parse_tsv(tsv)

    words = read(png)
    hit = locate(words, width, height)
    if hit or not locate(words, width, height, True):
        return hit
    # Roblox sometimes renders the reconnect label almost as dark as the dialog.
    from PIL import Image

    gray = Image.open(io.BytesIO(png)).convert("L")
    output = io.BytesIO()
    left, top = width // 2, int(height * 0.54)
    crop = gray.crop((left, top, int(width * 0.74), int(height * 0.77)))
    crop.point(lambda v: 255 if v > 47 else 0).save(output, format="PNG")
    labels = [(s, x + left, y + top, w, h) for s, x, y, w, h in read(output.getvalue())]
    return locate(words + labels, width, height)


def watch(pkg, interval, cooldown, cmd, probe=False):
    """Continuously scan foreground app for disconnect dialog and tap Reconnect."""
    validate_package(pkg)
    parent = os.environ.get("REJOIN_PARENT")

    def run(command):
        if parent and str(os.getppid()) != parent:
            raise SystemExit
        p = subprocess.run(cmd + [command], capture_output=True, timeout=25)
        if p.returncode and p.returncode != 1:
            raise RuntimeError("Android shell")
        return p.stdout

    guard = "dumpsys window | grep 'mCurrentFocus=' | grep -Fq ' " + pkg + "/'"

    def log(msg):
        error = msg.startswith("Lỗi")
        label = "LỖI" if error else "OCR"
        msg = f"{pkg} · {msg}"
        if parent:
            clock = time.strftime("%H:%M:%S")
            tag = f"{label:<5}"
            if sys.stdout.isatty() and not os.environ.get("NO_COLOR"):
                clock = f"\033[90m{clock}\033[0m"
                tag = f"\033[1;{31 if error else 32}m{tag}\033[0m"
            print(f"{clock}  {tag}  {msg}", flush=True)
        with open("log", "a", encoding="utf8") as f:
            print(time.strftime("%F %T"), f" [{label}] {msg}", file=f)

    errors = 0
    while True:
        try:
            hit = scan(run, guard)
            if probe:
                print(
                    "Reconnect " + str(hit)
                    if hit
                    else "Không thấy nút hoặc Roblox chưa ở trước."
                )
                return
            if hit:
                time.sleep(1)
                second = scan(run, guard)
                if confirm(hit, second) and not Path("running/stop").exists():
                    x, y = second
                    if b"TAPPED" in run(guard + f" && input tap {x} {y} && echo TAPPED"):
                        log("Đã bấm Reconnect")
                        time.sleep(cooldown)
                        continue
            errors = 0
        except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as exc:
            if probe:
                raise
            if errors % 10 == 0:
                log("Lỗi quét Reconnect: " + type(exc).__name__)
            errors += 1
        time.sleep(interval)
