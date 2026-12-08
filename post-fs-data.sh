#!/system/bin/sh
# PressGuard: prepare config on first install.

case "$0" in
  */*) MODDIR=${0%/*} ;;
  *)   MODDIR=/data/adb/modules/pressguard ;;
esac
PGDIR=/data/adb/pressguard

mkdir -p "$PGDIR" "$PGDIR/run"
# Staging area for recordings made before the helper app is available.
# /sdcard is created later in service.sh: at this stage the FUSE daemon is not
# up yet, and creating it here would leave a root-owned, mislabelled directory.
mkdir -p "$PGDIR/records" 2>/dev/null

# The old module used a different id, so the module manager would keep both
# enabled and both guards would count the same power key. Disable the old one
# as early as possible; the user can remove it from the manager afterwards.
OLD_MODDIR=/data/adb/modules/powerguard
if [ -d "$OLD_MODDIR" ] && [ "$OLD_MODDIR" != "$MODDIR" ]; then
  touch "$OLD_MODDIR/disable" 2>/dev/null
fi

# Migrate state from the pre-rename module. Records on /sdcard are left alone.
OLD_PGDIR=/data/adb/powerguard
if [ -d "$OLD_PGDIR" ]; then
  [ -f "$OLD_PGDIR/config.conf" ] && [ ! -f "$PGDIR/config.conf" ] \
    && cp -f "$OLD_PGDIR/config.conf" "$PGDIR/config.conf"
  if [ -d "$OLD_PGDIR/records" ]; then
    for f in "$OLD_PGDIR"/records/*; do
      [ -f "$f" ] || continue
      cp -f "$f" "$PGDIR/records/" 2>/dev/null
    done
  fi
fi

if [ ! -f "$PGDIR/config.conf" ]; then
  cp "$MODDIR/config.conf" "$PGDIR/config.conf"
  chmod 600 "$PGDIR/config.conf"
fi

exit 0
