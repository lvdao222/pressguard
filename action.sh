#!/system/bin/sh
# PowerGuard control script.
# Usage: action.sh [status|start|stop|restart|test-record|test-record-now|
#                   test-notify|test-cancel|test-alarm-safe|open-dialer|
#                   probe-dialer|diagnose|selftest|fix-perms]

case "$0" in
  */*) MODDIR=${0%/*} ;;
  *)   MODDIR=/data/adb/modules/powerguard ;;
esac
PGDIR=/data/adb/powerguard
PIDFILE=$PGDIR/run/powerguard.pid
LOG=$PGDIR/powerguard.log
HELPER=com.powerguard.notifier
HELPER_FILES=/data/data/$HELPER/files
mkdir -p "$PGDIR" "$PGDIR/run" "$PGDIR/records" 2>/dev/null

log() {
  echo "$1"
  echo "$(date '+%m-%d %H:%M:%S') A $1" >> "$LOG"
}

running() {
  [ -f "$PIDFILE" ] || return 1
  pid=$(cat "$PIDFILE" 2>/dev/null)
  [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null
}

guard_pids() {
  for d in /proc/[0-9]*; do
    p=${d#/proc/}
    case "$p" in
      ''|*[!0-9]*) continue ;;
    esac
    [ "$p" = "$$" ] && continue
    [ -r "$d/cmdline" ] || continue
    cmd=$(tr '\0' ' ' < "$d/cmdline" 2>/dev/null)
    case "$cmd" in
      *app_process*com.powerguard.recorder.Main*)
        case "$cmd" in
          *record-helper*) continue ;;
        esac
        echo "$p"
        ;;
    esac
  done
}

stop_guard() {
  # Let a root-fallback recording close its WAV before the parent is killed.
  # The child is deliberately not matched by guard_pids().
  echo stop > "$PGDIR/run/root_record_stop" 2>/dev/null
  if [ -f "$PIDFILE" ]; then
    pid=$(cat "$PIDFILE" 2>/dev/null)
    [ -n "$pid" ] && kill "$pid" 2>/dev/null
    rm -f "$PIDFILE"
  fi
  # pkill -f matches this script's own command line, so match on cmdline
  # content that only the guard process can have.
  for p in $(guard_pids); do
    kill "$p" 2>/dev/null
  done
  # Killing is asynchronous; wait so the next instance can take the file lock.
  for i in 1 2 3 4 5 6 7 8 9 10; do
    [ -z "$(guard_pids)" ] && break
    sleep 0.3
  done
  # A guard stuck in a slow recording stop still holds the single-instance
  # file lock. SIGKILL releases it; without this the next guard exits
  # immediately and every injected test press is silently lost.
  for p in $(guard_pids); do
    kill -9 "$p" 2>/dev/null
  done
  for i in 1 2 3 4 5 6 7 8 9 10; do
    [ -z "$(guard_pids)" ] && break
    sleep 0.2
  done
}

start_guard() {
  stop_guard
  cd "$MODDIR" || exit 1
  export CLASSPATH="$MODDIR/bin/classes.dex"
  export ANDROID_DATA=/data
  export ANDROID_ROOT=/system
  nohup app_process /system/bin com.powerguard.recorder.Main \
    >> "$PGDIR/stdout.log" 2>&1 &
  echo $! > "$PIDFILE"
  sleep 2
  if running; then
    log "PowerGuard started (pid $(cat "$PIDFILE"))"
  else
    log "PowerGuard failed to start; see $PGDIR/stdout.log"
    return 1
  fi
}

helper_version() {
  dumpsys package "$HELPER" 2>/dev/null | grep -m1 versionName \
    | sed 's/.*versionName=//'
}

ensure_helper() {
  need=0
  installed=""
  if ! pm path "$HELPER" >/dev/null 2>&1; then
    need=1
  else
    installed=$(helper_version)
    case "$installed" in
      *1.3.2*) ;;
      *) need=1 ;;
    esac
  fi
  [ "$need" = "1" ] || return 0

  echo "正在安装/更新辅助 APK（当前版本：${installed:-未安装}）..."
  cp -f "$MODDIR/app/PowerGuard.apk" /data/local/tmp/pg.apk || return 1
  chmod 644 /data/local/tmp/pg.apk
  restorecon /data/local/tmp/pg.apk 2>/dev/null
  INSTALL_LOG=/data/local/tmp/pg-install.log
  pm install -r /data/local/tmp/pg.apk > "$INSTALL_LOG" 2>&1 || true
  if ! grep -q "Success" "$INSTALL_LOG" 2>/dev/null; then
    if grep -qE "INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match" \
        "$INSTALL_LOG" 2>/dev/null; then
      echo "检测到签名不一致，卸载旧辅助 APK 后重装（录音文件不受影响）..."
      pm uninstall "$HELPER" >/dev/null 2>&1
      pm install /data/local/tmp/pg.apk >> "$INSTALL_LOG" 2>&1 || true
    fi
  fi
  cat "$INSTALL_LOG"
  if ! grep -q "Success" "$INSTALL_LOG" 2>/dev/null \
      || ! pm path "$HELPER" >/dev/null 2>&1; then
    rm -f /data/local/tmp/pg.apk "$INSTALL_LOG"
    echo "辅助 APK 安装失败，录音将退回 root 兜底（无通知）"
    return 1
  fi
  rm -f /data/local/tmp/pg.apk "$INSTALL_LOG"
}

grant_helper() {
  pm grant "$HELPER" android.permission.RECORD_AUDIO 2>/dev/null
  pm grant "$HELPER" android.permission.POST_NOTIFICATIONS 2>/dev/null
  pm grant "$HELPER" android.permission.WAKE_LOCK 2>/dev/null
  pm grant "$HELPER" android.permission.CALL_PHONE 2>/dev/null
  appops set "$HELPER" RECORD_AUDIO allow 2>/dev/null
  appops set "$HELPER" SYSTEM_ALERT_WINDOW allow 2>/dev/null
  appops set "$HELPER" MANAGE_EXTERNAL_STORAGE allow 2>/dev/null
  cmd appops set "$HELPER" START_FOREGROUND allow 2>/dev/null
  cmd appops set "$HELPER" RUN_IN_BACKGROUND allow 2>/dev/null
  dumpsys deviceidle whitelist +"$HELPER" >/dev/null 2>&1
}

stop_helper_recording() {
  pm path "$HELPER" >/dev/null 2>&1 || return 0
  am start-foreground-service --user 0 -a com.powerguard.notifier.STOP \
    -n "$HELPER/.RecorderService" >/dev/null 2>&1
  sleep 1
}

case "$1" in
  status)
    if running; then
      echo "running: pid $(cat "$PIDFILE")"
    else
      echo "not running"
    fi
    echo "helper: $(pm path $HELPER 2>/dev/null | head -1 | sed 's/package://')"
    echo "helper version: $(helper_version)"
    if [ -f "$HELPER_FILES/heartbeat.txt" ]; then
      age=$(( $(date +%s) - $(stat -c %Y "$HELPER_FILES/heartbeat.txt" 2>/dev/null || echo 0) ))
      echo "recording: yes (heartbeat ${age}s ago)"
    else
      echo "recording: no"
    fi
    echo "config: $PGDIR/config.conf"
    echo "records: /sdcard/PowerGuard"
    echo "--- recent log ---"
    tail -15 "$LOG" 2>/dev/null
    ;;
  open-dialer)
    echo "打开紧急拨号盘并输入 ${2:-110}（不会点击拨号）"
    ensure_helper
    grant_helper
    cd "$MODDIR" || exit 1
    export CLASSPATH="$MODDIR/bin/classes.dex"
    export ANDROID_DATA=/data
    export ANDROID_ROOT=/system
    app_process /system/bin com.powerguard.recorder.Main open-dialer "${2:-110}" 2>&1
    ;;
  probe-dialer)
    echo "诊断紧急拨号链路（不会点击拨号）"
    ensure_helper
    grant_helper
    cd "$MODDIR" || exit 1
    export CLASSPATH="$MODDIR/bin/classes.dex"
    export ANDROID_DATA=/data
    export ANDROID_ROOT=/system
    app_process /system/bin com.powerguard.recorder.Main probe-dialer "${2:-110}" 2>&1
    ;;
  start)
    start_guard
    ;;
  stop)
    stop_guard
    stop_helper_recording
    log "PowerGuard stopped"
    ;;
  restart)
    start_guard
    ;;
  test-record)
    ensure_helper
    grant_helper
    stop_helper_recording
    start_guard
    rm -f "$PGDIR/run/inject_presses" "$PGDIR/run/inject_cancel"
    echo "模拟 5 次短按（无需真的按电源键）"
    echo "5" > "$PGDIR/run/inject_presses"
    sleep 25
    tail -12 "$LOG"
    echo "---"
    echo "录音目录: /sdcard/PowerGuard"
    ls -l /sdcard/PowerGuard 2>/dev/null | tail -3
    echo "--- app log ---"
    tail -8 "$HELPER_FILES/powerguard-app.log" 2>/dev/null
    echo "--- root recorder log ---"
    tail -8 "$PGDIR/root-recorder.log" 2>/dev/null
    echo "--- status ---"
    if [ -f "$HELPER_FILES/heartbeat.txt" ]; then
      age=$(( $(date +%s) - $(stat -c %Y "$HELPER_FILES/heartbeat.txt" 2>/dev/null || echo 0) ))
      echo "helper heartbeat: ${age}s ago"
    else
      echo "helper heartbeat: missing (helper never started recording)"
    fi
    [ -f "$HELPER_FILES/error.txt" ] && {
      echo "helper error:"
      cat "$HELPER_FILES/error.txt"
      echo
    }
    echo "停止录音：按音量减，或执行 sh $MODDIR/action.sh test-cancel"
    ;;
  test-cancel)
    echo "模拟音量减：取消报警倒计时 / 停止录音"
    echo "cancel" > "$PGDIR/run/inject_cancel"
    sleep 1
    tail -5 "$LOG"
    ;;
  test-alarm-safe)
    mkdir -p "$PGDIR/run"
    ensure_helper
    grant_helper
    stop_helper_recording
    TEST_TOKEN="safe-test-$(date +%s)-$$"
    echo "--- $TEST_TOKEN ---" >> "$LOG"
    # Runtime-only safe switch. Do not edit config.conf: the user may have
    # SAFE_TEST=0 for real use, and a failed sed would silently persist.
    echo $(( $(date +%s) + 600 )) > "$PGDIR/run/force_safe"
    # Always restart for a test. A stale guard from an older build would keep
    # using the old alarm code, which is exactly what made a retest look dead.
    start_guard
    echo "安全测试：模拟 20 次短按，走完整报警流程，但不会点击拨号"
    rm -f "$PGDIR/run/inject_presses" "$PGDIR/run/inject_cancel"
    echo "20" > "$PGDIR/run/inject_presses"
    echo "等待倒计时和界面操作..."
    sleep 32
    tail -30 "$LOG"
    echo "---"
    echo "当前界面："
    dumpsys window 2>/dev/null | grep -m1 mCurrentFocus
    echo "如果屏幕上显示紧急拨号盘且号码为 110，说明报警链路正常。"
    echo "失败请执行: sh $MODDIR/action.sh probe-dialer"
    # Only clear the safety marker if the sequence actually finished. If it
    # failed, keep it (it expires in 10 minutes) so a retry can never place a
    # real call by accident.
    if tail -400 "$LOG" 2>/dev/null | sed -n "/--- $TEST_TOKEN ---/,\$p" \
        | grep -q "safe test finished, ok=true"; then
      rm -f "$PGDIR/run/force_safe"
    else
      echo "安全测试未完成，安全标记保留 10 分钟；诊断后可执行："
      echo "rm -f /data/adb/powerguard/run/force_safe"
    fi
    ;;
  diagnose)
    echo "== device =="
    getprop ro.product.model
    getprop ro.build.version.release
    getprop ro.miui.ui.version.name
    echo "== guard =="
    running && echo "running pid $(cat "$PIDFILE")" || echo "not running"
    echo "== config =="
    grep -vE '^#|^$' "$PGDIR/config.conf" 2>/dev/null
    echo "== log (last 40) =="
    tail -40 "$LOG" 2>/dev/null
    echo "== stdout (last 20) =="
    tail -20 "$PGDIR/stdout.log" 2>/dev/null
    echo "== screen =="
    dumpsys window | grep -m1 -E "mCurrentFocus"
    dumpsys window | grep -m1 -E "isKeyguardShowing"
    dumpsys power | grep -m1 -E "mWakefulness="
    echo "== emergency dialer =="
    cmd package resolve-activity --brief -a com.android.phone.EmergencyDialer.DIAL -d tel:110 2>&1 | tail -2
    cmd package resolve-activity --brief -a android.intent.action.DIAL_EMERGENCY 2>&1 | tail -2
    echo "== helper activity =="
    cmd package resolve-activity --brief -n $HELPER/.EmergencyActivity 2>&1 | tail -2
    echo "helper version: $(helper_version)"
    echo "== helper app log =="
    tail -20 "$HELPER_FILES/powerguard-app.log" 2>/dev/null
    echo "== helper files =="
    ls -l "$HELPER_FILES" 2>/dev/null | tail -10
    [ -f "$HELPER_FILES/error.txt" ] && {
      echo "helper error:"
      cat "$HELPER_FILES/error.txt"
      echo
    }
    echo "== root recorder log =="
    tail -20 "$PGDIR/root-recorder.log" 2>/dev/null
    echo "== ui dump =="
    uiautomator dump /data/local/tmp/pg_diag.xml >/dev/null 2>&1
    if [ -f /data/local/tmp/pg_diag.xml ]; then
      grep -oE 'text="[^"]+"' /data/local/tmp/pg_diag.xml | sort -u | head -20
      grep -oE 'resource-id="[^"]+"' /data/local/tmp/pg_diag.xml | grep -iE 'dial|call|digits' | sort -u | head -10
    else
      echo "ui dump failed"
    fi
    ;;
  selftest)
    echo "运行自检（不需要守护进程运行）"
    cd /data/adb/modules/powerguard || exit 1
    export CLASSPATH=/data/adb/modules/powerguard/bin/classes.dex
    export ANDROID_DATA=/data
    export ANDROID_ROOT=/system
    app_process /system/bin com.powerguard.recorder.Main selftest
    ;;
  test-record-now)
    echo "直接录音 5 秒（不依赖按键，也不需要守护进程）"
    cd /data/adb/modules/powerguard || exit 1
    export CLASSPATH=/data/adb/modules/powerguard/bin/classes.dex
    export ANDROID_DATA=/data
    export ANDROID_ROOT=/system
    app_process /system/bin com.powerguard.recorder.Main record 5
    ;;
  test-notify)
    echo "只测试通知 APK：启动录音 5 秒后停止"
    ensure_helper
    grant_helper
    am start -W --user 0 -n $HELPER/.SilentStartActivity
    sleep 5
    am start-foreground-service --user 0 -a com.powerguard.notifier.STOP \
      -n $HELPER/.RecorderService
    sleep 2
    echo "--- app log ---"
    tail -6 "$HELPER_FILES/powerguard-app.log" 2>/dev/null
    [ -f "$HELPER_FILES/error.txt" ] && {
      echo "--- error ---"
      cat "$HELPER_FILES/error.txt"
      echo
    }
    echo "--- files ---"
    ls -l /sdcard/PowerGuard 2>/dev/null | tail -3
    ;;
  fix-perms)
    pm grant $HELPER android.permission.RECORD_AUDIO 2>/dev/null
    pm grant $HELPER android.permission.POST_NOTIFICATIONS 2>/dev/null
    pm grant $HELPER android.permission.CALL_PHONE 2>/dev/null
    appops set $HELPER RECORD_AUDIO allow 2>/dev/null
    cmd appops set $HELPER START_FOREGROUND allow 2>/dev/null
    cmd appops set $HELPER RUN_IN_BACKGROUND allow 2>/dev/null
    dumpsys deviceidle whitelist +$HELPER >/dev/null 2>&1
    echo "permissions re-applied"
    ;;
  *)
    echo "usage: action.sh [status|start|stop|restart|test-record|test-record-now|test-notify|test-cancel|test-alarm-safe|open-dialer|probe-dialer|diagnose|selftest|fix-perms]"
    ;;
esac
