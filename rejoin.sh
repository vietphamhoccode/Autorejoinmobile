#!/data/data/com.termux/files/usr/bin/bash
set -u
umask 077
dir="$HOME/.rejoin"
lock="$dir/running"
mkdir -p "$dir" || exit 1
self=$(realpath "$0")
cd "$dir" || exit 1
fail(){ echo "Lỗi: $*" >&2; exit 1; }
continuous=0
event(){
    local label=$1 color=$2 msg=$3
    if [[ -n ${app_tag:-} ]]; then msg="$app_tag · $msg"; fi
    printf '%s  [%-5s] %s\n' "$(date '+%F %T')" "$label" "$msg" >> log
    if ((continuous)); then
        if [[ -t 1 && -z ${NO_COLOR:-} ]]; then
            printf '\033[90m%s\033[0m  \033[1;%sm%-5s\033[0m  %s\n' "$(date '+%T')" "$color" "$label" "$msg"
        else
            printf '%s  %-5s  %s\n' "$(date '+%T')" "$label" "$msg"
        fi
    fi
}
log(){ event INFO 36 "$*"; }
active(){
    [[ -s "$lock/pid" ]] && read -r pid < "$lock/pid" &&
        [[ $pid =~ ^[1-9][0-9]*$ ]] && kill -0 "$pid" 2>/dev/null || return 1
    if [[ -d /system/bin ]]; then
        tr "\0" "\n" < "/proc/$pid/cmdline" | grep -Fxq _worker
    fi
}
parse(){
    local url='^https://(www\.|m\.)?roblox\.com/([a-zA-Z-]+/)?games/([1-9][0-9]{0,18})([/?#].*)?$'
    if [[ $1 =~ $url ]]; then id=${BASH_REMATCH[3]}
    elif [[ $1 =~ ^(roblox://placeId=)?([1-9][0-9]{0,18})$ ]]; then id=${BASH_REMATCH[2]}
    else fail "Nhập Place ID hoặc link roblox.com/games/ID/..."; fi
    link="roblox://placeId=$id"
}
helper="$(dirname "$self")/monitor.py"
backend_pref=auto
read_target(){
    local target_values
    target_values=$(cd "$(dirname "$helper")" && python monitor.py target) || exit 1
    IFS=$'\t' read -r pkg backend_pref <<< "$target_values"
}
watch=0
configured=0
read_config(){
    local values
    values=$(python "$helper" config) || exit 1
    IFS=$'\t' read -r link id pkg minutes kind watch interval cooldown backend_pref <<< "$values"
    [[ ${1:-} != routing ]] || return 0
    configured=1
    check_ocr
}
check_ocr(){
    if [[ $watch == 1 ]]; then
        command -v tesseract >/dev/null || fail "Thiếu OCR. Chạy pkg install tesseract"
        python -c 'import PIL.Image' || fail "Chạy pkg install python-pillow"
        local tess_dir
        tess_dir=$(dirname "$helper")
        [[ -s "$tess_dir/vie.traineddata" ]] ||
            tesseract --list-langs 2>&1 | grep -qx eng ||
            fail "Thiếu dữ liệu OCR (eng/vie)."
    fi
}
backend(){
    mode=${REJOIN_MODE:-$backend_pref}
    if [[ $mode == auto ]]; then
        if command -v rish >/dev/null || [[ -f "$HOME/rish" ]]; then mode=rish
        elif command -v su >/dev/null && [[ $(timeout 3 su -c 'id -u' 2>/dev/null) == 0 ]]; then mode=su
        elif command -v adb >/dev/null; then mode=adb
        else fail "Cần Shizuku + rish, adb không dây hoặc quyền root (su)."; fi
    fi
    case $mode in
      rish)
        if command -v rish >/dev/null; then cmd=(rish -c)
        elif [[ -f "$HOME/rish" ]]; then cmd=(sh "$HOME/rish" -c)
        else fail "Không thấy rish"; fi ;;
      adb)
        serial=${REJOIN_SERIAL:-}
        if [[ -z $serial ]]; then
            while read -r address state rest; do
                if [[ $state == device && $address =~ ^127\.0\.0\.1:[0-9]+$ ]]; then
                    [[ -z $serial ]] || fail "Có nhiều kết nối. Chọn REJOIN_SERIAL."
                    serial=$address
                fi
            done < <(adb devices)
            if [[ -z $serial && -s "$dir/last-adb" ]]; then
                read -r saved < "$dir/last-adb"
                if [[ $saved =~ ^127\.0\.0\.1:[0-9]{1,5}$ ]]; then
                    timeout 8 adb connect "$saved" >/dev/null 2>&1 || :
                    if [[ $(timeout 5 adb -s "$saved" get-state 2>/dev/null) == device ]]; then
                        serial=$saved
                    fi
                fi
            fi
            if [[ -z $serial ]] && command -v su >/dev/null && [[ $(timeout 3 su -c 'id -u' 2>/dev/null) == 0 ]]; then
                su -c 'setprop service.adb.tcp.port 5555 && stop adbd && start adbd' >/dev/null 2>&1 || :
                sleep 1
                timeout 8 adb connect 127.0.0.1:5555 >/dev/null 2>&1 || :
                if [[ $(timeout 5 adb -s 127.0.0.1:5555 get-state 2>/dev/null) == device ]]; then
                    serial=127.0.0.1:5555
                fi
            fi
        fi
        [[ $serial =~ ^127\.0\.0\.1:[0-9]{1,5}$ ]] || {
            if command -v su >/dev/null 2>&1; then
                fail "Chưa có kết nối ADB 127.0.0.1:CỔNG. Nếu dùng máy root (UGPhone), cấp root cho Termux rồi chạy: rejoinon root"
            fi
            fail "Cần đúng một kết nối adb connect 127.0.0.1:CỔNG trên máy."
        }
        export REJOIN_SERIAL="$serial"
        cmd=(adb -s "$serial" shell) ;;
      su)
        command -v su >/dev/null || fail "Không tìm thấy su. Kiểm tra quyền root của Termux."
        cmd=(su -c)
        remote "id -u" && [[ $result == 0 ]] || fail "Termux chưa được cấp root. Kiểm tra su -c 'id -u'." ;;
      *) fail "Chọn rish, adb hoặc su";;
    esac
    export REJOIN_MODE="$mode"
}
remote(){
    local rc=0
    result=$(timeout -k 3 30 "${cmd[@]}" "$1" 2>&1) || rc=$?
    result=${result//$'\r'/}
    ((rc==0)) && [[ ! $result =~ (Error:|Exception|Permission\ denial|Failure|not\ found) ]]
}
resolve(){
    remote "cmd package resolve-activity --brief --user current -a android.intent.action.VIEW -d '$link' -p $pkg" &&
        [[ $'\n'$result == *$'\n'"$pkg/"* ]]
}
pause_for(){
    sleep "$1" &
    nap=$!
    wait "$nap" || exit 1
    nap=''
}
process_state(){
    state=unknown
    if remote "pidof $pkg || { [ \$? -eq 1 ] && echo MISSING; }"; then
        if [[ $result == MISSING ]]; then state=absent
        elif [[ $result =~ ^[0-9]+([[:space:]]+[0-9]+)*$ ]]; then state=running; fi
    fi
}
schedule(){
    due=$((SECONDS+period))
    if [[ $kind == watch ]]; then
        next='Tắt lịch định kỳ'
    else
        next="Lần tiếp theo lúc $(date -d "@$(($(date +%s)+period))" '+%T')"
    fi
    printf '%s • Place %s • %s • %s\n' "$pkg" "$id" "$mode" "$next" > "${info_file:-$lock/info}"
    event LỊCH 36 "$next"
}
banner(){
    local rows cols line n=0
    local -a art colors=(159 123 87 81 75 69)
    cols=64
    if [[ -t 0 ]]; then
        read -r rows cols < <(stty size 2>/dev/null) || cols=64
    fi
    if ((cols>=61)); then
        art=(
            '  █ █   ██  ██ ██ ██████ ██████ █████▄ ██  ██ ▄████▄ ██    ██'
            ' █████  ██  ██ ██ ██       ██   ██  ██ ██  ██ ██  ██ ███  ███'
            '  █ █   ██  ██ ██ █████    ██   █████▀ ██████ ██████ ██ ██ ██'
            ' █████  ██  ██ ██ ██       ██   ██     ██  ██ ██  ██ ██    ██'
            '  █ █    ████  ██ ██       ██   ██     ██  ██ ██  ██ ██    ██'
            '  █ █     ▀▀   ██ ██████   ██   ██     ██  ██ ██  ██ ██    ██'
        )
    elif ((cols>=39)); then
        art=(
            ' █ █  █ █ █ ███ ███ ███ █ █ ███ █   █'
            '█████ █ █ █ █    █  █ █ █ █ █ █ ██ ██'
            ' █ █  █ █ █ ██   █  ███ ███ ███ █ █ █'
            '█████ █ █ █ █    █  █   █ █ █ █ █   █'
            ' █ █   █  █ ███  █  █   █ █ █ █ █   █'
        )
    else
        art=()
    fi
    printf '\n'
    for line in "${art[@]}"; do
        if [[ -t 0 && -z ${NO_COLOR:-} ]]; then
            printf '\033[38;5;%sm%s\033[0m\n' "${colors[n]}" "$line"
        else
            printf '%s\n' "$line"
        fi
        ((n+=1))
    done
    printf '\n  #VIETPHAM  •  ROBLOX AUTO REJOIN\n  ────────────────────────────────\n'
}
supervise(){
    local period=$((minutes*60))
    local due next state previous=unknown action retry=0
    local target="Công khai" ocr="Tắt" plan="$minutes phút / lần"
    [[ $link != https:* ]] || target="VIP"
    [[ $watch == 0 ]] || ocr="Mỗi $interval giây"
    [[ $kind != watch ]] || plan="Tắt"
    if ((continuous)) && [[ -z ${app_tag:-} ]]; then
        banner
        printf '  Package      %s\n' "$pkg"
        printf '  Place ID     %s  •  %s\n  Kết nối      %s\n  Định kỳ      %s\n  Reconnect    %s\n  App đã tắt   Mở lại sau 5 giây\n' "$id" "$target" "${mode^^}" "$plan" "$ocr"
        printf '  Ctrl+C       Dừng tool\n  ───────────────────────────────\n'
    fi
    schedule
    while [[ ! -e "$lock/stop" ]]; do
        process_state
        if [[ $state == unknown ]]; then
            [[ $previous == error ]] || event LỖI 31 "Không đọc được tiến trình. Kiểm tra $mode."
            previous=error
            pause_for 3
            continue
        fi
        if [[ $state == absent ]]; then
            if ((SECONDS<retry)); then pause_for 2; continue; fi
            if [[ -e "$lock/killed.$pkg" ]]; then
                rm -f "$lock/killed.$pkg"
                action="force-stop"
                event MỞ 36 "Đã kill tab game — mở lại ngay • $target"
            else
                event CHỜ 33 "Roblox đã tắt. Kiểm tra lại sau 5 giây."
                pause_for 5
                process_state
                if [[ $state == running ]]; then
                    event OK 32 "Hủy mở lại vì Roblox đã chạy."
                    previous=running
                    schedule
                    continue
                elif [[ $state != absent ]]; then
                    event LỖI 31 "Chưa xác nhận được trạng thái. Tạm hoãn."
                    pause_for 3
                    continue
                fi
                action=''
                event MỞ 36 "Mở lại Roblox • $target"
            fi
        else
            [[ $previous == running ]] || event OK 32 "Roblox đang chạy."
            previous=running
            retry=0
            if [[ $kind == watch ]] || ((SECONDS<due)); then pause_for 2; continue; fi
            action="force-stop"
            event LỊCH 36 "Đến giờ vào lại game — kill tab game và mở lại."
        fi
        [[ ! -e "$lock/stop" ]] || break
        if [[ -n $action ]]; then
            remote "am force-stop --user current $pkg" || :
            pause_for 1
        fi
        [[ ! -e "$lock/stop" ]] || break
        if resolve && [[ ! -e "$lock/stop" ]] &&
           remote "am start --user current -a android.intent.action.VIEW -d '$link' -p $pkg" &&
           [[ $result == *Starting:* ]]; then
            touch "$lock/starting.$pkg" 2>/dev/null || :
            event OK 32 "Đã gửi lệnh mở game."
            previous=starting
            retry=$((SECONDS+20))
            schedule
        else
            event LỖI 31 "Không mở được game. Thử lại sau 20 giây."
            retry=$((SECONDS+20))
            due=$retry
        fi
        pause_for 2
    done
}
cleanup(){
    if [[ ${#children[@]} -gt 0 ]]; then
        kill "${children[@]}" 2>/dev/null || :
        wait "${children[@]}" 2>/dev/null || :
    fi
    [[ -z ${monitor:-} ]] || kill "$monitor" 2>/dev/null || :
    [[ -z ${nap:-} ]] || kill "$nap" 2>/dev/null || :
    if [[ ${wake:-0} == 1 ]]; then termux-wake-unlock || :; fi
    rm -f "$lock/pid" "$lock/info" "$lock/stop" "$lock"/info.*
    rmdir "$lock" 2>/dev/null || :
}
children=()
read_row(){
    local line=${1%$'\r'}
    IFS=$'\t' read -r link id pkg minutes kind watch interval cooldown backend_pref <<< "$line"
}
prepare_apps(){
    local data row
    data=$(python "$helper" rows) || exit 1
    mapfile -t apps <<< "$data"
    read_row "${apps[0]}"
    check_ocr
    backend
    for row in "${apps[@]}"; do
        read_row "$row"
        resolve || fail "$pkg không nhận link. Kiểm tra package và VIP."
    done
}
run_apps(){
    local i row
    continuous=1
    prepare_apps
    if [[ $mode == adb ]]; then echo "$serial" > "$dir/last-adb"; fi
    mkdir "$lock" 2>/dev/null || fail "Đã có lịch."
    trap cleanup EXIT
    trap 'log "Đã dừng toàn bộ app"; exit 0' TERM INT HUP
    echo "$$" > "$lock/pid"
    wake=0
    if command -v termux-wake-lock >/dev/null && termux-wake-lock; then wake=1; fi
    banner
    printf '  %s app • %s • Place %s • %s phút\n' "${#apps[@]}" "${mode^^}" "$id" "$minutes"
    for i in "${!apps[@]}"; do
        read_row "${apps[i]}"
        target="Công khai"
        [[ $link != https:* ]] || target=VIP
        printf '  [%02d] %s  ·  %s\n' "$((i+1))" "$pkg" "$target"
    done
    printf '  Ctrl+C  Dừng tất cả\n  ────────────────────────────────\n'
    for i in "${!apps[@]}"; do
        read_row "${apps[i]}"
        (
            trap 'exit 0' TERM HUP INT
            trap '[[ -z ${nap:-} ]] || kill "$nap" 2>/dev/null || :' EXIT
            app_tag=$(printf '[%02d]' "$((i+1))")
            info_file="$lock/info.$i"
            supervise
        ) &
        children+=("$!")
        if [[ $watch == 1 ]]; then
            REJOIN_PARENT=$$ OMP_THREAD_LIMIT=1 python "$helper" watch "$pkg" "$interval" "$cooldown" "${cmd[@]}" &
            children+=("$!")
        fi
    done
    wait -n || :
    fail "Một tiến trình theo dõi đã thoát. Xem nhật ký và chạy lại."
}
worker(){
    if [[ ${4:-} == continuous ]]; then continuous=1; fi
    if [[ $1 == config || $1 == watch ]]; then
        read_config
        [[ $1 != watch ]] || kind=watch
        if ((continuous)) && [[ $kind == once ]]; then kind=loop; fi
        set -- "$id" "$minutes" "$kind"
    else read_target; parse "$1"; fi
    backend
    mkdir "$lock" 2>/dev/null || fail "Đã có lịch hoặc khóa cũ. Xem status."
    trap cleanup EXIT
    trap 'log "Đã dừng Rejoin"; exit 0' TERM INT HUP
    echo "$$" > "$lock/pid"
    wake=0
    if command -v termux-wake-lock >/dev/null && termux-wake-lock; then wake=1; fi
    if ((!continuous)); then log "Bắt đầu • $id • $2 phút • $3 • $mode"; fi
    if [[ $watch == 1 ]]; then
        if ((continuous)); then export REJOIN_PARENT=$$; fi
        OMP_THREAD_LIMIT=1 python "$helper" watch "$pkg" "$interval" "$cooldown" "${cmd[@]}" &
        monitor=$!
        if ((!continuous)); then log "Quét Reconnect mỗi $interval giây • $pkg"; fi
        if [[ $3 == watch && $continuous == 0 ]]; then
            echo "Chỉ theo dõi Reconnect • $pkg" > "$lock/info"
            wait "$monitor"
            return
        fi
    fi
    if ((continuous)); then supervise; return; fi
    while :; do
        echo "Place $id • $2 phút • $3 • $mode • lần tới $(date -d "@$(($(date +%s)+$2*60))" '+%F %T')" > "$lock/info"
        sleep "$(($2*60))" &
        nap=$!
        wait "$nap" || exit 1
        nap=''
        [[ ! -e "$lock/stop" ]] || break
        if ! resolve; then
            log "Dừng trước khi đóng Roblox. Kiểm tra quyền và link."; exit 1
        fi
        [[ ! -e "$lock/stop" ]] || break
        if ! remote "am force-stop --user current $pkg && am start --user current -a android.intent.action.VIEW -d '$link' -p $pkg" ||
           [[ $result != *Starting:* ]]; then
            if [[ $configured == 1 ]]; then result="Kiểm tra quyền và link."; fi
            log "Lỗi mở game, dừng lịch: $result"; exit 1
        fi
        log "Đã gửi lệnh mở Place $id"
        [[ $3 == loop && ! -e "$lock/stop" ]] || break
    done
    log "Kết thúc lịch"
}
pair_phone(){
    command -v adb >/dev/null || fail "Chạy pkg install android-tools trước."
    echo "Bật Gỡ lỗi không dây. Chọn Ghép nối bằng mã, giữ cửa sổ đó mở ở chế độ chia đôi màn hình."
    read -rp "Cổng ghép nối (Enter nếu đã ghép): " port
    if [[ -n $port ]]; then
        [[ $port =~ ^[0-9]{1,5}$ ]] || fail "Cổng không hợp lệ."
        adb pair "127.0.0.1:$port" || fail "Không ghép được."
    fi
    read -rp "Cổng kết nối ở trang Gỡ lỗi không dây: " port
    [[ $port =~ ^[0-9]{1,5}$ ]] || fail "Cổng không hợp lệ."
    adb connect "127.0.0.1:$port"
    [[ $(adb -s "127.0.0.1:$port" get-state) == device ]] || fail "Chưa kết nối."
    echo "Đã kết nối. Chạy lại menu để hẹn giờ."
}
if (($#==0)); then
    echo "REJOIN  /  TERMUX"
    echo "1  Chạy config.json     2  Trạng thái     3  Dừng     4  Kiểm tra     5  Kết nối ADB"
    echo "6  Hẹn thủ công (không OCR)    7  Chỉ theo dõi Reconnect"
    read -rp "Chọn: " choice || exit 1
    case $choice in
      1) set -- start;;
      7) set -- watch;;
      6) read -rp "Place ID hoặc URL game: " place
         read -rp "Sau bao nhiêu phút? " minutes
         read -rp "Lặp lại mỗi chu kỳ? [y/N] " again
         kind=once; [[ $again == [yY] ]] && kind=loop
         set -- start "$place" "$minutes" "$kind";;
      2) set -- status;;
      3) set -- stop;;
      5) pair_phone; exit $?;;
      4) set -- check;;
      *) exit 1;;
    esac
fi
case $1 in
    menu)
        if [[ -s "$lock/pid" ]] && ! active; then cleanup; fi
        [[ ! -d $lock ]] || fail "Tool đang chạy. Dùng rejoinon status hoặc rejoinon stop."
        REJOIN_BANNER="$(banner)" python "$helper" menu || exit $?
        if [[ -t 1 ]]; then printf '\033[2J\033[H'; fi
        exec bash "$self" _worker multi ;;
    root|adb|auto)
        active && fail "Nhấn Ctrl+C hoặc chạy rejoinon stop trước khi đổi quyền."
        if [[ $1 == root ]]; then
            REJOIN_MODE=su
            backend
            python "$helper" set backend su || exit 1
            echo "Đã lưu chế độ root. Không cần ADB."
        elif [[ $1 == adb ]]; then
            REJOIN_MODE=adb
            backend
            echo "$serial" > "$dir/last-adb"
            python "$helper" set backend adb || exit 1
            echo "Đã bật và lưu chế độ ADB ($serial)."
        else
            python "$helper" set backend auto || exit 1
            echo "Đã chuyển về chế độ tự chọn rish hoặc ADB."
        fi ;;
    packages)
        routing=$(python "$helper" routing) || exit 1
        IFS=$'\t' read -r link backend_pref <<< "$routing"
        backend
        remote "cmd package query-activities --brief --components --user current -a android.intent.action.VIEW -d '$link'" ||
            fail "Không đọc được danh sách ứng dụng nhận link."
        echo "Package nhận link Roblox trên máy"
        printf '%s\n' "$result" | sed -nE 's@^([a-zA-Z][a-zA-Z0-9_.]*)/.*@\1@p' | sort -u
        echo "Chỉ chọn đúng bản Roblox của bạn bằng rejoinon use TÊN_PACKAGE." ;;
    use)
        [[ $# == 2 ]] || fail "Cú pháp: rejoinon use TÊN_PACKAGE"
        active && fail "Nhấn Ctrl+C hoặc chạy rejoinon stop trước khi đổi package."
        routing=$(python "$helper" routing) || exit 1
        IFS=$'\t' read -r link backend_pref <<< "$routing"
        pkg=$(python "$helper" package "$2") || exit 1
        backend
        resolve || fail "$pkg không nhận link hiện tại. Đã giữ nguyên cấu hình."
        python "$helper" set package "$pkg" || exit 1
        echo "Đã chọn $pkg. Gõ rejoinon để chạy." ;;
    continuous)
        if [[ -s "$lock/pid" ]] && ! active; then cleanup; fi
        [[ ! -d $lock ]] || fail "Đã có lịch. Xem bash ~/rejoin/rejoin.sh status."
        read_config
        backend
        resolve || fail "Kiểm tra quyền Android và link game."
        if [[ $mode == adb ]]; then echo "$serial" > "$dir/last-adb"; fi
        exec bash "$self" _worker config "$minutes" "$kind" continuous ;;
    pair) pair_phone ;;
    check|start|watch|probe)
        if [[ $1 == check && $# == 1 ]]; then
            prepare_apps
            for row in "${apps[@]}"; do
                read_row "$row"
                echo "OK • $mode • $pkg"
            done
            exit 0
        fi
        target=config
        if (($#==1)); then
            read_config
            if [[ $1 == watch ]]; then
                [[ $watch == 1 ]] || fail "Bật auto_reconnect trong config.json"
                kind=watch
                target=watch
            fi
        else
        [[ $1 == start || $1 == check ]] || fail "Chạy lệnh không kèm ID."
        read_target
        parse "$2"
        target=$id
        minutes=${3:-1}; kind=${4:-once}
        [[ $minutes =~ ^[1-9][0-9]{0,3}$ ]] && ((minutes<=1440)) || fail "Nhập 1–1440 phút."
        [[ $kind == once || $kind == loop ]] || fail "Dùng once hoặc loop."
        fi
        if [[ ( $1 == start || $1 == watch ) && -d $lock ]]; then fail "Đã có lịch. Dùng stop trước."; fi
        backend
        if [[ $1 == probe ]]; then
            [[ $watch == 1 ]] || fail "Bật auto_reconnect trước."
            python "$helper" probe "$pkg" "$interval" "$cooldown" "${cmd[@]}"
            exit $?
        fi
        resolve || fail "Không xác nhận được Roblox xử lý link qua $mode."
        destination="Place $id"
        [[ $link != https:* ]] || destination="VIP"
        echo "OK • $mode • $pkg • $destination"
        [[ $1 != check ]] || exit 0
        nohup bash "$self" _worker "$target" "$minutes" "$kind" </dev/null >> "$dir/output" 2>&1 &
        child=$!
        for ((i=0;i<50;i++)); do
            if active && [[ $pid == "$child" ]]; then echo "Đã chạy ($kind). Mở game ngay."; exit 0; fi
            sleep 0.1
        done
        tail -5 output; fail "Chưa xác nhận được lịch. Xem status." ;;
    _worker)
        if [[ $2 == multi ]]; then run_apps; else worker "$2" "$3" "$4" "${5:-}"; fi ;;
    status)
        if active; then cat "$lock"/info* 2>/dev/null || echo "Đang khởi động"
        else echo "Không có lịch đang chạy."; fi
        [[ ! -f log ]] || tail -5 log ;;
    stop)
        if active; then
            touch "$lock/stop"
            kill -TERM "$pid" 2>/dev/null || :
            for ((i=0;i<60;i++)); do
                [[ -d $lock ]] || break
                sleep 0.1
            done
            [[ ! -d $lock ]] || fail "Đang chờ lệnh Android kết thúc. Kiểm tra status."
            log "Đã dừng thủ công"
        elif [[ -d $lock ]]; then cleanup; fi
        echo "Đã dừng." ;;
    *) fail "Dùng bash rejoin.sh [check | start | watch | probe | start ID PHÚT once/loop | status | stop]";;
esac
