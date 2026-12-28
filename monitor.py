"""Backwards-compatible shim for the modular `autorejoin` package."""

from autorejoin import (  # noqa: F401
    CONFIG,
    confirm,
    edit_config,
    locate,
    menu,
    parse_tsv,
    save_config,
    scan,
    settings,
    targets,
    validate_package,
    watch,
)
from autorejoin.cli import main

if __name__ == "__main__":
    main()
