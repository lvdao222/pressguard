#!/system/bin/sh
# PressGuard: stop the guard and remove runtime state (records are kept).

PIDFILE=/data/adb/pressguard/run/pressguard.pid

if [ -f "$PIDFILE" ]; then
  pid=$(cat "$PIDFILE" 2>/dev/null)
  [ -n "$pid" ] && kill "$pid" 2>/dev/null
fi
for d in /proc/[0-9]*; do
  p=${d#/proc/}
  case "$p" in
    ''|*[!0-9]*) continue ;;
  esac
  [ -r "$d/cmdline" ] || continue
  case "$(tr '\0' ' ' < "$d/cmdline" 2>/dev/null)" in
    *app_process*com.pressguard.recorder.Main*) kill "$p" 2>/dev/null ;;
  esac
done

# The helper app is installed by the module; do not leave it behind.
am stopservice -n com.pressguard.notifier/.RecorderService 2>/dev/null
pm uninstall com.pressguard.notifier >/dev/null 2>&1
am stopservice -n com.powerguard.notifier/.RecorderService 2>/dev/null
pm uninstall com.powerguard.notifier >/dev/null 2>&1

rm -rf /data/adb/pressguard

# Recordings are intentionally preserved under /sdcard/PressGuard.
exit 0
