#!/usr/bin/env bash
set -eu
umask 077

REPO_URL="${REJOIN_REPO_URL:-https://github.com/vietphamhoccode/Autorejoinmobile}"
BRANCH="${REJOIN_BRANCH:-main}"
PREFIX="${PREFIX:-$HOME/.local}"
dest="$HOME/rejoin"
bin="$PREFIX/bin/rejoinon"

run_priv() {
    if [[ $(id -u) -eq 0 ]]; then
        "$@"
    elif command -v sudo >/dev/null 2>&1; then
        sudo "$@"
    else
        echo "Cần quyền root hoặc sudo để chạy: $*" >&2
        exit 1
    fi
}

find_python() {
    if command -v python >/dev/null 2>&1; then
        command -v python
    elif command -v python3 >/dev/null 2>&1; then
        command -v python3
    else
        return 1
    fi
}

install_deps() {
    if [[ -d /data/data/com.termux/files/usr ]] && command -v pkg >/dev/null 2>&1; then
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
        if ! find_python >/dev/null 2>&1 || ! "$(find_python)" -c "import PIL.Image" >/dev/null 2>&1; then
            need+=("python-pillow")
        fi
        if command -v adb >/dev/null 2>&1 && ! adb version >/dev/null 2>&1; then
            need+=("libc++" "android-tools")
        fi
        if command -v tesseract >/dev/null 2>&1 && ! tesseract --version >/dev/null 2>&1; then
            need+=("libc++" "tesseract")
        fi
        if (( ${#need[@]} > 0 )); then
            echo "Cài đặt all-in-one (Termux): ${need[*]}"
            export DEBIAN_FRONTEND=noninteractive
            dpkg --configure -a --force-confdef --force-confold >/dev/null 2>&1 || :
            pkg update -y
            pkg upgrade -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold"
            pkg install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" "${need[@]}"
        fi
        return 0
    fi

    local missing_sys=0
    find_python >/dev/null 2>&1 || missing_sys=1
    command -v tesseract >/dev/null 2>&1 || missing_sys=1
    command -v adb >/dev/null 2>&1 || missing_sys=1
    command -v git >/dev/null 2>&1 || missing_sys=1
    command -v curl >/dev/null 2>&1 || missing_sys=1
    if (( missing_sys )) || ! "$(find_python)" -c "import PIL.Image" >/dev/null 2>&1; then
        if command -v apt-get >/dev/null 2>&1; then
            echo "Cài đặt all-in-one (apt)..."
            run_priv env DEBIAN_FRONTEND=noninteractive apt-get update -y
            run_priv env DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" bash coreutils grep python3 python3-pip python3-pil tesseract-ocr android-tools-adb git curl
        elif command -v dnf >/dev/null 2>&1; then
            echo "Cài đặt all-in-one (dnf)..."
            run_priv dnf install -y bash coreutils grep python3 python3-pip python3-pillow tesseract android-tools git curl
        elif command -v pacman >/dev/null 2>&1; then
            echo "Cài đặt all-in-one (pacman)..."
            run_priv pacman -Sy --noconfirm --needed bash coreutils grep python python-pillow tesseract android-tools git curl
        elif command -v apk >/dev/null 2>&1; then
            echo "Cài đặt all-in-one (apk)..."
            run_priv apk add --no-cache bash coreutils grep python3 py3-pip py3-pillow tesseract-ocr android-tools git curl
        elif command -v brew >/dev/null 2>&1; then
            echo "Cài đặt all-in-one (Homebrew)..."
            brew install python tesseract android-platform-tools git curl
        else
            if find_python >/dev/null 2>&1; then
                echo "Bỏ qua cài gói hệ thống (không có trình quản lý gói được hỗ trợ)."
            else
                echo "Không nhận diện được trình quản lý gói. Hãy cài sẵn python3, pillow, tesseract, adb." >&2
                exit 1
            fi
        fi
    fi

    local py
    py=$(find_python) || { echo "Không tìm thấy Python sau khi cài đặt." >&2; exit 1; }
    if ! "$py" -c "import PIL.Image" >/dev/null 2>&1; then
        echo "Cài đặt Pillow qua pip..."
        "$py" -m pip install --user pillow >/dev/null 2>&1 || "$py" -m pip install --user --break-system-packages pillow
    fi
}

if [[ ${REJOIN_SKIP_DEPS:-0} != 1 ]]; then
    install_deps
fi

mkdir -p "$PREFIX/bin"
if ! command -v python >/dev/null 2>&1 && command -v python3 >/dev/null 2>&1; then
    ln -sf "$(command -v python3)" "$PREFIX/bin/python"
    export PATH="$PREFIX/bin:$PATH"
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

mkdir -p "$dest"
if [[ $src != "$(cd "$dest" && pwd -P)" ]]; then
    for name in rejoin.sh monitor.py vie.traineddata pyproject.toml; do
        [[ -f "$src/$name" ]] && cp "$src/$name" "$dest/$name"
    done
    rm -rf "$dest/autorejoin"
    cp -r "$src/autorejoin" "$dest/autorejoin"
    [[ -f "$dest/config.json" ]] || cp "$src/config.json" "$dest/config.json"
fi

if [[ ${REJOIN_SKIP_DEPS:-0} != 1 ]]; then
    if [[ ! -s "$dest/vie.traineddata" ]] && command -v curl >/dev/null 2>&1; then
        echo "Đang tải vie.traineddata..."
        curl -fsSL "$REPO_URL/raw/$BRANCH/vie.traineddata" -o "$dest/vie.traineddata" || :
    fi
    if command -v tesseract >/dev/null 2>&1 && ! tesseract --list-langs 2>&1 | grep -qx eng; then
        tess_sys="$PREFIX/share/tessdata"
        if [[ -d $tess_sys && -w $tess_sys ]] || mkdir -p "$tess_sys" 2>/dev/null; then
            if command -v curl >/dev/null 2>&1; then
                echo "Thiếu dữ liệu OCR eng — đang tải tự động..."
                curl -fsSL "https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata" -o "$tess_sys/eng.traineddata" || :
            fi
        fi
    fi
fi

py_cmd=$(find_python)
"$py_cmd" "$dest/monitor.py" validate

tmp=$(mktemp "$PREFIX/bin/.rejoinon.XXXXXX")
cat > "$tmp" <<LAUNCH
#!/usr/bin/env bash
# Termux Rejoin launcher
export PATH="$PREFIX/bin:\$PATH"
case \${1:-} in
    '') exec bash "\$HOME/rejoin/rejoin.sh" menu ;;
    root|adb|auto|packages|use|check|status|stop) exec bash "\$HOME/rejoin/rejoin.sh" "\$@" ;;
    *) echo 'rejoinon [root | adb | auto | packages | use PACKAGE | check | status | stop]' >&2; exit 1 ;;
esac
LAUNCH
chmod 700 "$tmp"
mv -f "$tmp" "$bin"

echo "Đã cài rejoinon • Cấu hình: $dest/config.json"
if [[ ":$PATH:" != *":$PREFIX/bin:"* ]]; then
    echo "Thêm vào PATH nếu chưa có: export PATH=\"$PREFIX/bin:\$PATH\""
fi
