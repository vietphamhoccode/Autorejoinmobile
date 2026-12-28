#!/usr/bin/env bash
set -eu
umask 077

REPO_URL="${REJOIN_REPO_URL:-https://github.com/vietphamhoccode/Autorejoinmobile}"
BRANCH="${REJOIN_BRANCH:-main}"
PREFIX="${PREFIX:-$HOME/.local}"
dest="$HOME/rejoin"
bin="$PREFIX/bin/rejoinon"

is_termux=0
if [[ -d /data/data/com.termux/files/usr ]] && command -v pkg >/dev/null 2>&1; then
    is_termux=1
fi

install_termux_deps() {
    local need=()
    local pkg_map=(
        "bash:bash"
        "realpath:coreutils"
        "grep:grep"
        "adb:android-tools"
        "python:python"
        "tesseract:tesseract"
        "curl:curl"
        "git:git"
    )
    local entry cmd pkg_name
    for entry in "${pkg_map[@]}"; do
        cmd=${entry%%:*}
        pkg_name=${entry##*:}
        command -v "$cmd" >/dev/null 2>&1 || need+=("$pkg_name")
    done
    if ! python -c "import PIL.Image" >/dev/null 2>&1; then
        need+=("python-pillow")
    fi
    if (( ${#need[@]} > 0 )); then
        echo "Cài đặt gói phụ thuộc Termux: ${need[*]}"
        pkg update -y
        pkg install -y "${need[@]}"
    fi
}

if (( is_termux )) && [[ ${REJOIN_SKIP_DEPS:-0} != 1 ]]; then
    install_termux_deps
fi

if [[ -e $bin ]] && ! grep -Fxq '# Termux Rejoin launcher' "$bin"; then
    echo "Đã có lệnh khác tại $bin, chưa ghi đè." >&2
    exit 1
fi

script_dir=""
if [[ -n ${BASH_SOURCE[0]:-} && -f ${BASH_SOURCE[0]} ]]; then
    script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
fi

cleanup_tmp=""
trap '[[ -z ${cleanup_tmp:-} ]] || rm -rf "$cleanup_tmp"' EXIT

if [[ -n $script_dir && -f "$script_dir/rejoin.sh" && -d "$script_dir/autorejoin" ]]; then
    src="$script_dir"
else
    cleanup_tmp=$(mktemp -d)
    echo "Đang tải Autorejoinmobile từ GitHub ($BRANCH)..."
    if command -v git >/dev/null 2>&1; then
        git clone --depth 1 --branch "$BRANCH" "$REPO_URL.git" "$cleanup_tmp/src"
        src="$cleanup_tmp/src"
    elif command -v curl >/dev/null 2>&1 && command -v tar >/dev/null 2>&1; then
        curl -fsSL "$REPO_URL/archive/refs/heads/$BRANCH.tar.gz" | tar -xz -C "$cleanup_tmp"
        src=$(find "$cleanup_tmp" -mindepth 1 -maxdepth 1 -type d | head -n1)
    else
        echo "Cần git hoặc curl + tar để tải từ GitHub." >&2
        exit 1
    fi
fi

mkdir -p "$dest" "$PREFIX/bin"
if [[ $src != "$(cd "$dest" && pwd -P)" ]]; then
    for name in rejoin.sh monitor.py vie.traineddata pyproject.toml; do
        [[ -f "$src/$name" ]] && cp "$src/$name" "$dest/$name"
    done
    rm -rf "$dest/autorejoin"
    cp -r "$src/autorejoin" "$dest/autorejoin"
    [[ -f "$dest/config.json" ]] || cp "$src/config.json" "$dest/config.json"
fi

python "$dest/monitor.py" validate

tmp=$(mktemp "$PREFIX/bin/.rejoinon.XXXXXX")
cat > "$tmp" <<'LAUNCH'
#!/usr/bin/env bash
# Termux Rejoin launcher
case ${1:-} in
    '') exec bash "$HOME/rejoin/rejoin.sh" menu ;;
    root|auto|packages|use|check|status|stop) exec bash "$HOME/rejoin/rejoin.sh" "$@" ;;
    *) echo 'rejoinon [root | auto | packages | use PACKAGE | check | status | stop]' >&2; exit 1 ;;
esac
LAUNCH
chmod 700 "$tmp"
mv -f "$tmp" "$bin"

echo "Đã cài rejoinon • Cấu hình: $dest/config.json"
if [[ ":$PATH:" != *":$PREFIX/bin:"* ]]; then
    echo "Thêm vào PATH nếu chưa có: export PATH=\"$PREFIX/bin:\$PATH\""
fi
