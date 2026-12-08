#!/system/bin/sh
# PowerGuard: prepare config on first install.

case "$0" in
  */*) MODDIR=${0%/*} ;;
  *)   MODDIR=/data/adb/modules/powerguard ;;
esac
PGDIR=/data/adb/powerguard

mkdir -p "$PGDIR" "$PGDIR/run"
# Staging area for recordings made before the helper app is available.
# /sdcard is created later in service.sh: at this stage the FUSE daemon is not
# up yet, and creating it here would leave a root-owned, mislabelled directory.
mkdir -p "$PGDIR/records" 2>/dev/null

if [ ! -f "$PGDIR/config.conf" ]; then
  cp "$MODDIR/config.conf" "$PGDIR/config.conf"
  chmod 600 "$PGDIR/config.conf"
fi

exit 0
