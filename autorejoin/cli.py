"""CLI entrypoint for Autorejoinmobile."""

import json
import sys

from autorejoin.config import (
    CONFIG,
    edit_config,
    menu,
    save_config,
    targets,
    validate_package,
)
from autorejoin.ocr import watch


def main(argv=None):
    """Dispatch config, menu, probe, and watch commands."""
    args = sys.argv[1:] if argv is None else argv
    if not args:
        args = ["menu"]
    cmd = args[0]
    if cmd in ("config", "set", "package", "target", "menu", "rows", "validate", "routing"):
        try:
            c = json.loads(CONFIG.read_text(encoding="utf-8-sig"))
            if cmd == "menu":
                menu(c)
            elif cmd == "validate":
                targets(c)
            elif cmd == "rows":
                rows = targets(c)
                if not rows:
                    raise ValueError("Chưa chọn package. Mở rejoinon và chọn 1.")
                for row in rows:
                    print(*row, sep="\t")
            elif cmd == "routing":
                print("roblox://placeId=" + str(c["place_id"]), c.get("backend", "auto"), sep="\t")
                targets(c)
            elif cmd == "set":
                key, value = args[1:]
                if key not in ("backend", "package"):
                    raise ValueError("Trường không hợp lệ")
                if key == "package":
                    c = edit_config(c, "1", value)
                else:
                    c[key] = value
                save_config(c)
            elif cmd == "package":
                print(validate_package(args[1]))
            else:
                rows = targets(c)
                if len(rows) != 1:
                    raise ValueError(
                        "Chọn một package hoặc dùng menu rejoinon cho nhiều app"
                    )
                if cmd == "target":
                    print(rows[0][2], rows[0][-1], sep="\t")
                else:
                    print(*rows[0], sep="\t")
        except (KeyboardInterrupt, EOFError):
            sys.exit(130)
        except (KeyError, ValueError, TypeError, OSError, AttributeError) as e:
            sys.exit("Kiểm tra config.json: " + str(e))
    else:
        watch(args[1], int(args[2]), int(args[3]), args[4:], cmd == "probe")
