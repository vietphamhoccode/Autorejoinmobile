"""Autorejoinmobile — modular Termux/ADB/Shizuku Roblox auto-rejoin & OCR monitor."""

from autorejoin.config import (
    CONFIG,
    DEFAULT_CONFIG,
    edit_config,
    menu,
    save_config,
    settings,
    targets,
    validate_package,
)
from autorejoin.ocr import confirm, locate, parse_tsv, scan, watch

__all__ = [
    "CONFIG",
    "DEFAULT_CONFIG",
    "confirm",
    "edit_config",
    "locate",
    "menu",
    "parse_tsv",
    "save_config",
    "scan",
    "settings",
    "targets",
    "validate_package",
    "watch",
]
__version__ = "1.0.0"
