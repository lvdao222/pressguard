#!/system/bin/sh
# PowerGuard: start the root guard process after boot.

case "$0" in
  */*) MODDIR=${0%/*} ;;
  *)   MODDIR=/data/adb/modules/powerguard ;;
esac
PGDIR=/data/adb/powerguard
LOGDIR=$PGDIR
LOG=$LOGDIR/powerguard.log

mkdir -p "$PGDIR" "$PGDIR/run"
until [ "$(getprop sys.boot_completed)" = "1" ]; do
  sleep 2
done
sleep 5

# Create the recording folder only after boot: at service.sh start the FUSE
# daemon may not be ready, and an early mkdir leaves a root-owned directory
# that the helper app cannot write into on MIUI.
mkdir -p /sdcard/PowerGuard 2>/dev/null
chown 1023:1023 /sdcard/PowerGuard 2>/dev/null
chmod 0775 /sdcard/PowerGuard 2>/dev/null

# Install/refresh the helper app that owns the microphone and notification.
APK="$MODDIR/app/PowerGuard.apk"
if [ -f "$APK" ]; then
  NEED_INSTALL=0
  if ! pm path com.powerguard.notifier >/dev/null 2>&1; then
    NEED_INSTALL=1
  else
    INSTALLED=$(dumpsys package com.powerguard.notifier 2>/dev/null \
      | grep -m1 versionName | sed 's/.*versionName=//')
    case "$INSTALLED" in
      *1.3.2*) ;;
      *) NEED_INSTALL=1 ;;
    esac
  fi
  if [ "$NEED_INSTALL" = "1" ]; then
    # Wait for the package manager to finish scanning after boot; an install
    # fired too early fails silently and the guard then has no recorder.
    for i in 1 2 3 4 5 6 7 8 9 10; do
      pm path android >/dev/null 2>&1 && break
      sleep 2
    done
    # The package installer cannot read the module directory: files there are
    # labelled adb_data_file/ksu_file and pm dies with a Binder transaction
    # error. Copy to /data/local/tmp, which the installer can always read.
    INSTALL_APK=/data/local/tmp/powerguard-install.apk
    cp -f "$APK" "$INSTALL_APK" 2>/dev/null
    chmod 644 "$INSTALL_APK" 2>/dev/null
    restorecon "$INSTALL_APK" 2>/dev/null
    # Never redirect pm's output into /data/adb: that filesystem rejects the
    # write and pm then aborts with "Failed transaction (2147483646)".
    INSTALL_LOG=/data/local/tmp/powerguard-install.log
    for i in 1 2 3; do
      pm install -r "$INSTALL_APK" > "$INSTALL_LOG" 2>&1 || true
      if grep -q "Success" "$INSTALL_LOG" 2>/dev/null; then
        break
      fi
      if grep -qE "INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match" \
          "$INSTALL_LOG" 2>/dev/null; then
        # A user may have built the module with their own signing key. The
        # helper is disposable (recordings live in /sdcard), so replacing it
        # is safer than silently keeping an old incompatible version.
        pm uninstall com.powerguard.notifier >/dev/null 2>&1
        pm install "$INSTALL_APK" >> "$INSTALL_LOG" 2>&1 || true
        grep -q "Success" "$INSTALL_LOG" 2>/dev/null && break
      fi
      sleep 5
    done
    cat "$INSTALL_LOG" >> "$LOGDIR/install.log" 2>/dev/null
    rm -f "$INSTALL_LOG"
    rm -f "$INSTALL_APK"
    sleep 2
  fi
  # Grant the permissions the recorder needs; a freshly installed app has none.
  pm grant com.powerguard.notifier android.permission.RECORD_AUDIO 2>/dev/null
  pm grant com.powerguard.notifier android.permission.POST_NOTIFICATIONS 2>/dev/null
  pm grant com.powerguard.notifier android.permission.WAKE_LOCK 2>/dev/null
  pm grant com.powerguard.notifier android.permission.CALL_PHONE 2>/dev/null
  appops set com.powerguard.notifier RECORD_AUDIO allow 2>/dev/null
  appops set com.powerguard.notifier SYSTEM_ALERT_WINDOW allow 2>/dev/null
  # Needed so the helper can write /sdcard/PowerGuard directly on Android 13.
  appops set com.powerguard.notifier MANAGE_EXTERNAL_STORAGE allow 2>/dev/null
  dumpsys deviceidle whitelist +com.powerguard.notifier >/dev/null 2>&1
  cmd appops set com.powerguard.notifier RUN_IN_BACKGROUND allow 2>/dev/null
  cmd appops set com.powerguard.notifier RUN_ANY_IN_BACKGROUND allow 2>/dev/null
  cmd appops set com.powerguard.notifier START_FOREGROUND allow 2>/dev/null
  # Some ROMs gate emergency-call UI behind this op; harmless if unsupported.
  cmd appops set com.powerguard.notifier CALL_PHONE allow 2>/dev/null
  # MIUI/HyperOS background-start control; harmless elsewhere.
  cmd appops set com.powerguard.notifier AUTO_START allow 2>/dev/null
fi

PIDFILE=$PGDIR/run/powerguard.pid
if [ -f "$PIDFILE" ]; then
  OLD=$(cat "$PIDFILE" 2>/dev/null)
  if [ -n "$OLD" ] && kill -0 "$OLD" 2>/dev/null; then
    exit 0
  fi
fi

cd "$MODDIR" || exit 1
export CLASSPATH="$MODDIR/bin/classes.dex"
export ANDROID_DATA=/data
export ANDROID_ROOT=/system

echo "--- $(date) starting PowerGuard ---" >> "$LOG"
nohup app_process /system/bin com.powerguard.recorder.Main \
  >> "$LOGDIR/stdout.log" 2>&1 &
echo $! > "$PIDFILE"
exit 0
