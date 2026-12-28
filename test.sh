#!/usr/bin/env bash
set -eu
export PYTHONUTF8=1
export HOME=$(mktemp -d)
trap 'rm -rf "$HOME"' EXIT
export PATH="$HOME:$PATH" MSYS2_ARG_CONV_EXCL='*'
mkdir "$HOME/source"
cp -r rejoin.sh monitor.py config.json install.sh vie.traineddata autorejoin "$HOME/source/"
cd "$HOME/source"
sed -i 's/"package": ""/"package": "com.roblox.client"/' config.json
cat > "$HOME/rish" <<'EOF'
#!/usr/bin/env bash
echo "$*" >> "$HOME/calls"
case "$*" in
 *"id -u"*) echo "${MOCK_UID:-0}" ;;
 *"pidof net.other"*) echo 1234 ;;
 *"pidof "*) cat "$HOME/state" ;;
 *query-activities*) echo "net.example.Clone_03/.Launch" ;;
 *resolve-activity*net.example.Clone_03*) echo "net.example.Clone_03/.Launch" ;;
 *resolve-activity*net.other*) echo "net.other/.Launch" ;;
 *mCurrentFocus*) exit 1 ;;
 *resolve-activity*) echo "com.roblox.client/.Main" ;;
 *"am start"*) echo "${RESULT:-Starting: Intent}" ;;
 *) echo 2000 ;;
esac
EOF
chmod +x "$HOME/rish"
echo 2000 > "$HOME/state"
run(){ bash rejoin.sh "$@"; }
run check 123
cp "$HOME/rish" "$HOME/adb"
REJOIN_MODE=adb REJOIN_SERIAL=127.0.0.1:44444 run check 123
grep -q -- "-s 127.0.0.1:44444 shell cmd package" "$HOME/calls"
if REJOIN_MODE=adb REJOIN_SERIAL=192.168.1.5:5555 run check 123; then exit 1; fi
for x in '123;id' 0 https://www.roblox.com/share?code=123; do
 if run check "$x"; then exit 1; fi
done
if run start 123 0; then exit 1; fi
run start https://www.roblox.com/vi/games/123/Test 1 once
if run start 123 1; then exit 1; fi
run status
run stop
! grep -q force-stop "$HOME/calls" || exit 1
export REAL_SLEEP=$(command -v sleep)
cat > "$HOME/sleep" <<'EOF'
#!/usr/bin/env bash
if [[ $1 == 60 ]]; then "$REAL_SLEEP" 0.6; else "$REAL_SLEEP" "$1"; fi
EOF
chmod +x "$HOME/sleep"
run start 123 1 once
sleep 2
[[ $(grep -c 'force-stop --user current com.roblox.client && am start.*roblox://placeId=123' "$HOME/calls") == 1 ]]
run start 123 1 loop
sleep 2
run stop
[[ $(grep -c force-stop "$HOME/calls") -ge 3 ]]
export RESULT='Error: denied'
run start 123 1 loop
sleep 2
run status
grep -q 'Error: denied' "$HOME/.rejoin/log"
unset RESULT
mkdir "$HOME/tool"
cp -r rejoin.sh monitor.py config.json install.sh vie.traineddata autorejoin "$HOME/tool/"
cd "$HOME/tool"
unset MSYS2_ARG_CONV_EXCL
printf '#!/usr/bin/env bash\necho eng\n' > "$HOME/tesseract"
chmod +x "$HOME/tesseract"
if [[ $OSTYPE == msys* ]]; then
    # Native Windows Python cannot execute a POSIX shebang directly.
    export REAL_PYTHON=$(command -v python)
    cat > "$HOME/python" <<'EOF'
#!/usr/bin/env bash
if [[ ${2:-} == watch ]]; then
    exec "$REAL_PYTHON" "$1" "$2" "$3" "$4" "$5" "$(command -v bash)" "$HOME/rish" -c
fi
exec "$REAL_PYTHON" "$@"
EOF
    chmod +x "$HOME/python"
    hash -r
fi
run check
run watch
sleep 0.3
grep -q 'Reconnect' "$HOME/.rejoin/running/info"
run status
run stop
if grep -q 'Lỗi quét' "$HOME/.rejoin/log"; then exit 1; fi
python -c 'import json; p="config.json"; c=json.load(open(p)); c.update(vip_link="https://www.roblox.com/share?code=abc123&type=Server",auto_reconnect=False,minutes=1,mode="once");json.dump(c,open(p,"w"))'
run start
sleep 2
grep -q "am start.*share?code=abc123&type=Server" "$HOME/calls"
if grep -q abc123 "$HOME/.rejoin/log"; then exit 1; fi
export PREFIX="$HOME/prefix"
mkdir -p "$PREFIX/bin"
export PATH="$PREFIX/bin:$PATH"
bash install.sh
cd "$HOME"
sed -i 's/local period=\$((minutes\*60))/local period=2/' rejoin/rejoin.sh
command -v rejoinon
quick(){ bash "$PREFIX/bin/rejoinon" "$@"; }
cp rish su
if MOCK_UID=2000 quick root; then exit 1; fi
quick root
quick packages | grep -q net.example.Clone_03
quick use net.example.Clone_03
if quick use 'net.example;id'; then exit 1; fi
if quick use net.missing.app; then exit 1; fi
quick check | grep -q 'su • net.example.Clone_03'
mkdir -p .rejoin/running
echo 99999999 > .rejoin/running/pid
before=$(grep -c force-stop calls)
printf '1\nnet.example.Clone_03,net.other\n2\n60\n3\nhttps://www.roblox.com/share?code=abc123&type=Server,https://www.roblox.com/share?code=xyz321&type=Server\n4\n' > menu.input
bash "$PREFIX/bin/rejoinon" < menu.input > quick.log 2>&1 &
job=$!
trap 'kill -TERM "$job" 2>/dev/null || :; wait "$job" || :; rm -rf "$HOME"' EXIT
for ((i=0;i<95;i++)); do
    kill -0 "$job" 2>/dev/null || { cat quick.log; exit 1; }
    [[ $(grep -c force-stop calls) -ge $((before+2)) ]] && break
    sleep 0.1
done
kill -0 "$job"
[[ $(grep -c force-stop calls) -ge $((before+2)) ]]
grep -q 'force-stop --user current net.other && am start .*xyz321.* -p net.other' calls
grep -q 'force-stop --user current net.example.Clone_03 && am start .*abc123.* -p net.example.Clone_03' calls
if grep -Eq 'abc123.* -p net.other|xyz321.* -p net.example' calls; then exit 1; fi
kill -TERM "$job"
wait "$job" || :
cp tool/rejoin.sh rejoin/rejoin.sh
echo UNKNOWN > state
bash "$PREFIX/bin/rejoinon" <<< 4 > quick.log 2>&1 &
job=$!
sleep 2
grep -q 'Không đọc được tiến trình' quick.log
grep -q '#VIETPHAM' quick.log
grep -q '██' quick.log
echo MISSING > state
for ((i=0;i<40;i++)); do
    grep -q 'Roblox đã tắt' quick.log && break
    sleep 0.1
done
echo 2000 > state
sleep 6
grep -q 'Hủy mở lại' quick.log
echo MISSING > state
sleep 9
grep -q 'Mở lại Roblox' quick.log
grep -q 'pidof net.example.Clone_03' calls
grep -q 'force-stop --user current net.example.Clone_03 && am start .* -p net.example.Clone_03' calls
grep -q '^-c am start .*share?code=abc123.* -p net.example.Clone_03' calls
[[ $(grep -c '^-c am start .*share?code=abc123' calls) == 1 ]]
if grep -q '^-c am start .* -p net.other' calls; then exit 1; fi
kill -TERM "$job"
wait "$job" || :
trap 'rm -rf "$HOME"' EXIT
[[ ! -d .rejoin/running ]]
echo PASS

