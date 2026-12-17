#!/system/bin/sh
# ONextBox 휴대폰 자동 점검 스크립트 (읽기 위주, 설정 값은 바꾸지 않음)
#
# 실행 (Termux):
#   su -c "sh /경로/onextbox-device-check.sh"
#
# 하는 일
#   1. 휴대폰/모듈/LSPosed 상태와 ONextBox 설정 파일(lsp_features)을 복사
#   2. 홈, 앱 서랍, 최근 앱, 알림창, 제어 센터(레일 스크럽 포함), 볼륨 패널, 설정 앱을
#      차례로 열고 각 화면을 캡처
#   3. 도중에 SystemUI/런처/전화/설정 앱이 재시작되었는지, FATAL EXCEPTION 이 있었는지 기록
#   4. logcat(ONextBox-LSP, 크래시), LSPosed 모듈 로그, 안전 모드 상태, 앱 오류 기록 수집
#   5. 화면 꺼짐 시간 등 바꾼 값은 끝날 때(중간에 멈춰도) 원래대로 되돌림
#   결과: /sdcard/Download/onextbox-check-<시각>.tar.gz
#
# 옵션
#   --lock   마지막에 화면을 껐다 켜서 잠금 화면도 캡처 (잠금 해제는 직접 해야 함)
#
# 진행 중에는 휴대폰을 만지지 마세요. 약 3~4분 걸립니다.

export LC_ALL=C
PATH=/system/bin:/system/xbin:/vendor/bin:$PATH

LOCK_TEST=0
for a in "$@"; do
    case "$a" in
        --lock) LOCK_TEST=1 ;;
        -h|--help) sed -n 2,20p "$0"; exit 0 ;;
    esac
done

if [ "$(id -u)" != "0" ]; then
    echo "루트 권한이 필요합니다. su -c \"sh $0\" 로 실행하세요." >&2
    exit 1
fi

PKG=com.mi.onextbox
STAMP=$(date +%Y%m%d-%H%M%S)
NAME=onextbox-check-$STAMP
OUTDIR=/data/local/tmp/$NAME
FINAL=/sdcard/Download/$NAME.tar.gz
SHOTS=$OUTDIR/screens
mkdir -p "$SHOTS" "$OUTDIR/logs" "$OUTDIR/state" || exit 1
SUMMARY=$OUTDIR/summary.txt
STEP_NO=0
LOGCAT_SINCE=$(date '+%m-%d %H:%M:%S.000')

say() { echo "$*"; echo "$*" >> "$SUMMARY"; }

# ---- 원래 값 저장 / 복원 -------------------------------------------------
ORIG_TIMEOUT=$(settings get system screen_off_timeout 2>/dev/null)
ORIG_STAYON=$(settings get global stay_on_while_plugged_in 2>/dev/null)
RESTORED=0
restore() {
    [ "$RESTORED" = 1 ] && return
    RESTORED=1
    cmd statusbar collapse >/dev/null 2>&1
    input keyevent KEYCODE_HOME >/dev/null 2>&1
    if [ -n "$ORIG_TIMEOUT" ] && [ "$ORIG_TIMEOUT" != "null" ]; then
        settings put system screen_off_timeout "$ORIG_TIMEOUT"
    fi
    if [ -n "$ORIG_STAYON" ] && [ "$ORIG_STAYON" != "null" ]; then
        settings put global stay_on_while_plugged_in "$ORIG_STAYON"
    else
        svc power stayon false >/dev/null 2>&1
    fi
    echo "설정 복원: screen_off_timeout=$ORIG_TIMEOUT stay_on_while_plugged_in=$ORIG_STAYON" >> "$SUMMARY"
}
trap 'restore; echo "중단됨" >> "$SUMMARY"; exit 130' INT TERM HUP
trap 'restore' EXIT

settings put system screen_off_timeout 600000
svc power stayon true >/dev/null 2>&1

# ---- 도우미 -------------------------------------------------------------
pid_of() { pidof "$1" 2>/dev/null | tr ' ' '\n' | head -1; }

WATCH="com.android.systemui com.android.launcher com.android.phone com.android.settings system_server"
snapshot_pids() {
    for p in $WATCH; do echo "$p=$(pid_of $p)"; done
}

keyguard_showing() {
    dumpsys window 2>/dev/null | grep -qE 'mKeyguardShowing=true|isKeyguardShowing=true|KeyguardShowing=true'
}

wake_and_wait_unlock() {
    input keyevent KEYCODE_WAKEUP
    sleep 1
    i=0
    while keyguard_showing; do
        [ $i = 0 ] && echo ">> 잠금 화면입니다. 잠금을 해제해 주세요 (60초 대기)..."
        i=$((i + 1))
        [ $i -gt 60 ] && { say "!! 잠금이 해제되지 않아 화면 점검을 건너뜁니다."; return 1; }
        sleep 1
    done
    return 0
}

shot() {  # shot <이름>
    STEP_NO=$((STEP_NO + 1))
    f=$(printf '%s/%02d-%s.png' "$SHOTS" "$STEP_NO" "$1")
    screencap -p "$f" 2>/dev/null
    top=$(dumpsys activity activities 2>/dev/null | grep -m1 -E 'topResumedActivity|mResumedActivity' | sed 's/^ *//')
    echo "$(date +%H:%M:%S) [$STEP_NO] $1 | $top" >> "$OUTDIR/steps.txt"
}

# 단계 전후로 감시 대상 프로세스가 재시작되었는지 확인
step() {  # step <이름> <함수>
    before=$(snapshot_pids)
    echo ">> $1"
    "$2"
    sleep 1
    after=$(snapshot_pids)
    changed=""
    for line in $before; do
        p=${line%%=*}; old=${line#*=}
        new=$(echo "$after" | grep "^$p=" | cut -d= -f2)
        if [ -n "$old" ] && [ "$old" != "$new" ]; then changed="$changed $p($old->${new:-없음})"; fi
    done
    if [ -n "$changed" ]; then
        say "FAIL  $1  : 프로세스 재시작 감지:$changed"
        sleep 4   # 재시작이 끝나길 기다림
    else
        say "OK    $1"
    fi
}

read -r W H <<EOF
$(wm size | tail -1 | sed 's/.*: *//; s/x/ /')
EOF
[ -z "$W" ] && W=1264
[ -z "$H" ] && H=2780
CX=$((W / 2))

swipe() { input swipe "$1" "$2" "$3" "$4" "${5:-300}"; }

# ---- 1. 기본 정보 ---------------------------------------------------------
echo "ONextBox 점검 시작 $(date)"
{
    echo "== 점검 시각: $(date)"
    echo "== 기기: $(getprop ro.product.model) / $(getprop ro.product.device)"
    echo "== ColorOS: $(getprop ro.build.version.oplusrom) / $(getprop ro.build.display.id)"
    echo "== Android: $(getprop ro.build.version.release) (SDK $(getprop ro.build.version.sdk))"
    echo "== 화면: ${W}x${H}"
    echo "== ONextBox:"; dumpsys package $PKG 2>/dev/null | grep -E 'versionName|versionCode|lastUpdateTime' | head -3
    echo "== SystemUI:"; dumpsys package com.android.systemui 2>/dev/null | grep -E 'versionName' | head -1
    echo "== 런처:"; dumpsys package com.android.launcher 2>/dev/null | grep -E 'versionName' | head -1
    echo "== 업타임: $(uptime)"
} > "$OUTDIR/device.txt"
say "== ONextBox 자동 점검 $STAMP"
cat "$OUTDIR/device.txt" >> "$SUMMARY"
say ""
say "== 시작 시 프로세스"
snapshot_pids >> "$SUMMARY"
say ""

# 설정 파일과 앱 데이터 (읽기만, 복사)
APPDATA=/data/data/$PKG
[ -d "$APPDATA/shared_prefs" ] || APPDATA=/data/user/0/$PKG
cp "$APPDATA/shared_prefs/"*.xml "$OUTDIR/state/" 2>/dev/null
for db in app_errors.db app_errors.db-wal app_errors.db-shm; do
    [ -f "$APPDATA/databases/$db" ] && cp "$APPDATA/databases/$db" "$OUTDIR/state/"
done
ls -la "$APPDATA/shared_prefs" "$APPDATA/databases" "$APPDATA/files" /data/user_de/0/$PKG > "$OUTDIR/state/appdata-ls.txt" 2>&1
cp /data/user_de/0/$PKG/shared_prefs/*.xml "$OUTDIR/state/" 2>/dev/null

# 안전 모드 상태
{
    echo "boot_id: $(cat /proc/sys/kernel/random/boot_id)"
    for f in /data/system/onextbox-safe-mode/state.json \
             /data/user_de/0/com.android.systemui/files/onextbox-safe-mode/state.json \
             /data/user_de/0/com.android.phone/files/onextbox-safe-mode/state.json \
             /data/user_de/0/com.android.launcher/files/onextbox-safe-mode/state.json; do
        echo "--- $f"; cat "$f" 2>/dev/null || echo "(없음)"; echo
    done
} > "$OUTDIR/state/safe-mode.txt"
if grep -q '"blocked":true' "$OUTDIR/state/safe-mode.txt" 2>/dev/null; then
    say "!! 자동 안전 모드가 켜져 있습니다 (훅이 막힌 상태). safe-mode.txt 참고"
fi

# LSPosed 정보
{
    echo "== /data/adb/modules"; ls /data/adb/modules 2>&1
    for d in /data/adb/modules/*; do
        [ -f "$d/module.prop" ] && { echo "--- $d"; grep -E '^(id|name|version)=' "$d/module.prop"; [ -f "$d/disable" ] && echo "(비활성)"; }
    done
    echo "== lspd 로그 폴더"; ls -la /data/adb/lspd/log /data/adb/lspd/log.old 2>&1
} > "$OUTDIR/state/lsposed.txt"
cp /data/adb/lspd/config/modules_config.db* "$OUTDIR/state/" 2>/dev/null

# 접근성/알림 접근/오버레이 (노티패널)
{
    echo "accessibility: $(settings get secure enabled_accessibility_services)"
    echo "notification listeners: $(settings get secure enabled_notification_listeners)"
    echo "overlay: $(appops get $PKG SYSTEM_ALERT_WINDOW 2>&1)"
    echo "== 서비스"; dumpsys activity services $PKG 2>/dev/null | grep -E 'ServiceRecord|app=' | head -20
} > "$OUTDIR/state/notipanel.txt"

getprop | grep -E '^\[(persist\.sys\.)?oost\.' > "$OUTDIR/state/oost-props.txt"

# ---- 2. 화면 점검 ---------------------------------------------------------
if wake_and_wait_unlock; then
    say "== 화면 점검 (OK = 재시작 없음, 화면 내용은 캡처로 따로 확인)"

    s_home() { input keyevent KEYCODE_HOME; sleep 2; shot home; }
    s_home_page2() { swipe $((W * 4 / 5)) $((H / 2)) $((W / 5)) $((H / 2)) 250; sleep 1.5; shot home-page2; swipe $((W / 5)) $((H / 2)) $((W * 4 / 5)) $((H / 2)) 250; sleep 1; }
    s_drawer() { input keyevent KEYCODE_HOME; sleep 1; swipe $CX $((H * 85 / 100)) $CX $((H * 25 / 100)) 300; sleep 2; shot app-drawer; input keyevent KEYCODE_HOME; sleep 1.5; }
    s_folder() { input keyevent KEYCODE_HOME; sleep 1; swipe $CX $((H * 40 / 100)) $CX $((H * 75 / 100)) 300; sleep 2; shot home-swipe-down; input keyevent KEYCODE_BACK; input keyevent KEYCODE_HOME; sleep 1.5; }
    s_recents() { input keyevent KEYCODE_APP_SWITCH; sleep 2.5; shot recents; input keyevent KEYCODE_HOME; sleep 1.5; }
    s_notif() { cmd statusbar expand-notifications; sleep 2.5; shot notification-shade; cmd statusbar collapse; sleep 1.5; }
    s_cc() {
        cmd statusbar expand-settings; sleep 2.5; shot control-centre
        # 오른쪽 가장자리 레일을 누른 채로 아래로 끌어 패널 전환 애니메이션 확인
        # 레일 아이콘 위치(PLK110 실측): x≈96%, y≈50%(하트)~63%(+)
        rx=$((W * 96 / 100)); y0=$((H * 50 / 100)); y1=$((H * 54 / 100)); y2=$((H * 59 / 100))
        if input motionevent DOWN $rx $y0 >/dev/null 2>&1; then
            sleep 0.4
            input motionevent MOVE $rx $y1; sleep 0.5; shot cc-rail-scrub-1
            input motionevent MOVE $rx $y2; sleep 0.5; shot cc-rail-scrub-2
            input motionevent UP $rx $y2; sleep 1.5; shot cc-rail-after
        else
            swipe $rx $y0 $rx $y2 900; sleep 1.5; shot cc-rail-after
        fi
        cmd statusbar collapse; sleep 1
        cmd statusbar expand-settings; sleep 2; shot control-centre-reopen
        cmd statusbar collapse; sleep 1.5
    }
    s_cc_edit() {
        cmd statusbar expand-settings; sleep 2
        # 빈 칸 길게 누르기 = 편집 모드 진입 시도 (스톡 동작)
        input swipe $CX $((H * 75 / 100)) $CX $((H * 75 / 100)) 1200; sleep 2; shot cc-long-press
        input keyevent KEYCODE_BACK; sleep 1; cmd statusbar collapse; sleep 1.5
    }
    s_volume() { cmd media_session volume --show --stream 3 --adj same >/dev/null 2>&1; sleep 1.5; shot volume-panel; sleep 3; }
    s_settings() { am start -W -a android.settings.SETTINGS >/dev/null 2>&1; sleep 3; shot settings-home; swipe $CX $((H * 70 / 100)) $CX $((H * 30 / 100)) 300; sleep 1.5; shot settings-home-scrolled; am force-stop com.android.settings; sleep 1; }
    s_about() { am start -W -a android.settings.DEVICE_INFO_SETTINGS >/dev/null 2>&1; sleep 3; shot settings-about; am force-stop com.android.settings; sleep 1; }
    s_app() { monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4; shot onextbox-app; input keyevent KEYCODE_HOME; sleep 1.5; }

    step "홈 화면" s_home
    step "홈 화면 페이지 넘김" s_home_page2
    step "앱 서랍(위로 스와이프)" s_drawer
    step "홈에서 아래로 스와이프" s_folder
    step "최근 앱" s_recents
    step "알림창" s_notif
    step "제어 센터 + 페이지 레일" s_cc
    step "제어 센터 길게 누르기" s_cc_edit
    step "볼륨 패널" s_volume
    step "설정 앱 홈(애드온 진입점)" s_settings
    step "설정 > 휴대폰 정보" s_about
    step "ONextBox 앱 실행" s_app

    if [ "$LOCK_TEST" = 1 ]; then
        s_lock() { input keyevent KEYCODE_SLEEP; sleep 2; input keyevent KEYCODE_WAKEUP; sleep 2; shot lockscreen; }
        step "잠금 화면" s_lock
        say "(잠금 화면 캡처 후 잠금 해제는 직접 해 주세요)"
    fi
else
    say "화면 점검 건너뜀"
fi

# ---- 3. 로그 수집 ---------------------------------------------------------
echo ">> 로그 수집 중..."
say ""
say "== 종료 시 프로세스"
snapshot_pids >> "$SUMMARY"

logcat -d -b crash > "$OUTDIR/logs/logcat-crash-all.txt" 2>&1
logcat -d -v threadtime -T "$LOGCAT_SINCE" -b main,system,crash > "$OUTDIR/logs/logcat-during-test.txt" 2>&1
logcat -d -v threadtime -b main,system,crash | grep -E 'ONextBox|onextbox|FATAL EXCEPTION|AndroidRuntime|LSPosed|lspd|Xposed|DEBUG   : ' \
    > "$OUTDIR/logs/logcat-onextbox-all.txt" 2>&1

FATAL_DURING=$(grep -c 'FATAL EXCEPTION' "$OUTDIR/logs/logcat-during-test.txt" 2>/dev/null)
FATAL_ALL=$(grep -c 'FATAL EXCEPTION' "$OUTDIR/logs/logcat-crash-all.txt" 2>/dev/null)
say "FATAL EXCEPTION: 점검 중 ${FATAL_DURING:-0}건, 크래시 버퍼 전체 ${FATAL_ALL:-0}건"
grep -A3 'FATAL EXCEPTION' "$OUTDIR/logs/logcat-during-test.txt" 2>/dev/null | grep -E 'Process:|Exception|Error' | head -20 >> "$SUMMARY"

# LSPosed 모듈 로그 (최신 것 위주)
for dir in /data/adb/lspd/log /data/adb/lspd/log.old; do
    [ -d "$dir" ] || continue
    sub=$(basename "$dir")
    mkdir -p "$OUTDIR/logs/$sub"
    for f in $(ls -t "$dir"/modules_*.log "$dir"/verbose_*.log 2>/dev/null | head -4); do
        tail -n 20000 "$f" > "$OUTDIR/logs/$sub/$(basename "$f")"
    done
done
cat "$OUTDIR"/logs/log/modules_*.log 2>/dev/null | grep -E 'ONextBox' > "$OUTDIR/logs/lsposed-onextbox.txt"
ERR_LINES=$(grep -cE ' E/| W/|Exception|Error' "$OUTDIR/logs/lsposed-onextbox.txt" 2>/dev/null)
say "LSPosed ONextBox 로그: $(wc -l < "$OUTDIR/logs/lsposed-onextbox.txt" 2>/dev/null)줄, 경고/오류 의심 ${ERR_LINES:-0}줄"

dumpsys activity exit-info com.android.systemui 2>/dev/null | head -80 > "$OUTDIR/logs/exit-info-systemui.txt"
dumpsys activity exit-info com.android.launcher 2>/dev/null | head -80 > "$OUTDIR/logs/exit-info-launcher.txt"
ls -la /data/tombstones > "$OUTDIR/logs/tombstones-ls.txt" 2>&1
ls -t /data/tombstones/tombstone_* 2>/dev/null | head -2 | while read -r t; do head -c 200000 "$t" > "$OUTDIR/logs/$(basename "$t").txt"; done

# ---- 4. 마무리 ------------------------------------------------------------
restore
say ""
say "== 끝 $(date)"

echo ""; grep -E '^(OK|FAIL|!!|FATAL|LSPosed)' "$SUMMARY"
chown -R 0:0 "$OUTDIR"
cd /data/local/tmp && tar -czf "$FINAL" "$NAME" 2>/dev/null
if [ -f "$FINAL" ]; then
    rm -rf "$OUTDIR"
    SIZE=$(du -k "$FINAL" | cut -f1)
    echo ""
    echo "======================================"
    echo "완료! 결과 파일: $FINAL (${SIZE}KB)"
    echo "이 파일을 Claude 스레드에 올려 주세요."
    echo "======================================"
else
    echo "압축 실패. 폴더 그대로 남겨 둡니다: $OUTDIR" >&2
    exit 1
fi
