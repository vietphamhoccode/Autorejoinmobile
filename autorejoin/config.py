"""Configuration validation, editing, and interactive menu for Autorejoinmobile."""

import json
import os
import re
import sys
import tempfile
import time
from pathlib import Path
from urllib.parse import parse_qsl, urlsplit

CONFIG = Path(
    os.environ.get("REJOIN_CONFIG")
    or Path(__file__).resolve().parent.parent / "config.json"
)

DEFAULT_CONFIG = {
    "package": "",
    "backend": "auto",
    "place_id": 2753915549,
    "vip_link": "",
    "minutes": 60,
    "mode": "loop",
    "auto_reconnect": True,
    "scan_seconds": 12,
    "cooldown_seconds": 45,
}


def validate_package(pkg):
    """Validate an Android package identifier."""
    if (
        not isinstance(pkg, str)
        or len(pkg) > 255
        or not re.fullmatch(
            r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+", pkg
        )
    ):
        raise ValueError("Tên package Android không hợp lệ")
    return pkg


def save_config(c, config_path=None):
    """Validate and atomically write config.json."""
    target_path = Path(config_path) if config_path else CONFIG
    targets(c)
    with tempfile.NamedTemporaryFile(
        mode="w", encoding="utf8", dir=target_path.parent, delete=False
    ) as f:
        json.dump(c, f, ensure_ascii=False, indent=2)
        f.write("\n")
    os.replace(f.name, target_path)


def settings(c):
    """Validate and normalize a single-package config dictionary."""
    def number(key, lo, hi):
        n = c.get(key)
        if type(n) is not int or not lo <= n <= hi:
            raise ValueError(key)
        return n

    place = number("place_id", 1, 2**63 - 1)
    pkg, mode, enabled = c.get("package", ""), c["mode"], c["auto_reconnect"]
    if pkg != "":
        validate_package(pkg)
    backend = c.get("backend", "auto")
    if backend not in ("auto", "su", "adb", "rish"):
        raise ValueError("backend phải là auto, su, adb hoặc rish")
    if mode not in ("once", "loop", "watch") or type(enabled) != bool:
        raise ValueError("package / mode / auto_reconnect")
    if mode == "watch" and not enabled:
        raise ValueError("watch cần auto_reconnect")
    link = c["vip_link"]
    if link != "":
        if not isinstance(link, str) or not re.fullmatch(
            r"https://(?:www\.)?roblox\.com/[a-zA-Z0-9_?&=./%-]+", link
        ):
            raise ValueError("vip_link")
        u = urlsplit(link)
        items = parse_qsl(u.query, keep_blank_values=True, strict_parsing=True)
        q = dict(items)
        valid = lambda s: bool(re.fullmatch("[a-zA-Z0-9_-]{1,256}", s))
        if len(items) != len(q) or "%" in u.query:
            raise ValueError("vip_link")
        if re.fullmatch(r"/(?:[a-zA-Z-]+/)?share/?", u.path):
            if (
                set(q) != {"code", "type"}
                or q["type"] != "Server"
                or not valid(q["code"])
            ):
                raise ValueError("Cần link share loại Server")
        elif re.fullmatch(
            rf"/(?:[a-zA-Z-]+/)?games/{place}(?:/[^/]*)?/?", u.path
        ):
            if (
                set(q) != {"privateServerLinkCode"}
                or not valid(q["privateServerLinkCode"])
            ):
                raise ValueError("privateServerLinkCode")
        else:
            raise ValueError("Đường dẫn VIP hoặc Place ID không khớp")
    else:
        link = f"roblox://placeId={place}"
    return (
        link,
        place,
        pkg,
        number("minutes", 1, 1440),
        mode,
        int(enabled),
        number("scan_seconds", 5, 300),
        number("cooldown_seconds", 15, 3600),
        backend,
    )


def targets(c):
    """Expand comma-separated packages and VIP links into validated settings rows."""
    raw, vip = c.get("package", ""), c.get("vip_link", "")
    if not isinstance(raw, str) or not isinstance(vip, str):
        raise ValueError(
            "Package và link VIP cần là chuỗi phân cách bằng dấu phẩy"
        )
    if not raw.strip():
        if vip.strip():
            raise ValueError("Cần cấu hình package trước")
        settings(dict(c, package="", vip_link=""))
        return []
    packages = [validate_package(p.strip()) for p in raw.split(",")]
    if len(set(packages)) != len(packages):
        raise ValueError("Không được nhập trùng package")
    links = (
        [s.strip() for s in vip.split(",")]
        if vip.strip()
        else [""] * len(packages)
    )
    if len(links) != len(packages):
        raise ValueError(
            f"Cần {len(packages)} vị trí VIP, để trống vị trí chơi công khai"
        )
    return [
        settings(dict(c, package=p, vip_link=url))
        for p, url in zip(packages, links)
    ]


def edit_config(c, choice, value):
    """Apply a menu edit choice (1=package, 2=minutes, 3=vip_link) and validate."""
    out = c.copy()
    value = value.strip()
    if choice == "1":
        old = {
            r[2]: r[0] for r in targets(c) if r[0].startswith("https:")
        }
        packages = [validate_package(p.strip()) for p in value.split(",")]
        out["package"] = ",".join(packages)
        links = [old.get(p, "") for p in packages]
        out["vip_link"] = ",".join(links) if any(links) else ""
    elif choice == "2":
        if (
            not re.fullmatch("[0-9]{1,4}", value or "60")
            or not 1 <= int(value or "60") <= 1440
        ):
            raise ValueError("Nhập 1–1440 phút")
        out["minutes"] = int(value or "60")
    elif choice == "3":
        if not targets(c):
            raise ValueError("Cấu hình package trước khi thêm VIP")
        out["vip_link"] = ",".join(s.strip() for s in value.split(","))
    else:
        raise ValueError("Chọn từ 1 đến 4")
    targets(out)
    return out


def menu(c):
    """Interactive terminal menu for configuring packages, duration, and VIP links."""
    color = sys.stdout.isatty() and not os.getenv("NO_COLOR")

    def accent(text):
        return f"\033[1;96m{text}\033[0m" if color else text

    def flush_input():
        if not sys.stdin.isatty():
            return
        try:
            import termios

            time.sleep(0.05)
            termios.tcflush(sys.stdin.fileno(), termios.TCIFLUSH)
        except (ImportError, OSError):
            pass

    message = ""
    while True:
        rows = targets(c)
        if sys.stdout.isatty():
            print("\033[2J\033[H", end="")
        print(os.environ.get("REJOIN_BANNER", "#VIETPHAM"))
        print(
            f"  Place {c['place_id']}   •   {c['minutes']} phút   •   {len(rows)} app"
        )
        for n, r in enumerate(rows, 1):
            kind = "VIP" if r[0].startswith("https:") else "Công khai"
            print(f"  {n:02}  {r[2]}  ·  {kind}")
        print("\n  [1]  Cấu hình package")
        print("  [2]  Thời gian rejoin (phút)")
        print("  [3]  Server VIP từng app")
        print(accent("  [4]  START TOOLS"))
        print("  ────────────────────────────────")
        if message:
            print("  " + message)
        flush_input()
        choice = input("  Chọn 1–4  › ").strip()
        try:
            if choice == "4":
                if not rows:
                    raise ValueError("Chọn mục 1 để thêm package trước")
                return
            if choice == "1":
                flush_input()
                value = input("  Package (vd: com.roblox.client), cách nhau dấu phẩy › ")
            elif choice == "2":
                flush_input()
                value = input("  Số phút chung (Enter = 60) › ")
            elif choice == "3":
                if not rows:
                    raise ValueError("Cần cấu hình package trước")
                print("  Theo thứ tự app ở trên, cách nhau bằng dấu phẩy.")
                print("  Vị trí trống = công khai. Enter = xóa tất cả VIP.")
                flush_input()
                value = input("  Link VIP › ")
            else:
                raise ValueError("Chọn từ 1 đến 4")
            updated = edit_config(c, choice, value)
            save_config(updated)
            c = updated
            message = accent("Đã lưu config.json")
        except ValueError as e:
            message = f"Chưa lưu • {e}"
