#!/system/bin/sh
# A9摇杆 (com.whale.vpad) 开机自启 + 守护脚本
# 放到 /data/adb/service.d/ 下，随 root 开机自动执行：
#   1) 应用进程不在了就拉起前台服务（开机后不用再手动点一下）
#   2) 保持无障碍服务启用（控件用无障碍悬浮窗，避开 ColorOS 的第三方小窗画质规则，游戏不泛白）
#   3) 保持 whale_tidal 调度模块白名单包含本应用（否则会被当后台应用定时清理，控件一闪一闪）

PKG=com.whale.vpad
A11Y=com.whale.vpad/com.whale.vpad.VpadA11yService
TIDAL_CONF=/data/adb/modules/whale_tidal/config.conf
RELOAD=/data/adb/modules/whale_tidal/run/reload

ensure_a11y() {
  cur=$(settings get secure enabled_accessibility_services 2>/dev/null)
  # ColorOS 设置页开关写入的条目可能是短名（com.whale.vpad/.VpadA11yService），两种都要认，
  # 否则会被判成「没启用」再追加全名，列表里就出现重复条目。
  case "$cur" in
    *"com.whale.vpad/com.whale.vpad.VpadA11yService"*|*"com.whale.vpad/.VpadA11yService"*) ;;
    "null"|"") settings put secure enabled_accessibility_services "$A11Y" >/dev/null 2>&1 ;;
    *)         settings put secure enabled_accessibility_services "$cur:$A11Y" >/dev/null 2>&1 ;;
  esac
  en=$(settings get secure accessibility_enabled 2>/dev/null)
  [ "$en" = "1" ] || settings put secure accessibility_enabled 1 >/dev/null 2>&1
}

ensure_tidal() {
  [ -f "$TIDAL_CONF" ] || return 0
  grep -q "^BG_WHITELIST=.*$PKG" "$TIDAL_CONF" 2>/dev/null && return 0
  grep -q "^BG_WHITELIST=" "$TIDAL_CONF" 2>/dev/null || return 0
  sed -i "s/^BG_WHITELIST=.*/&,$PKG/" "$TIDAL_CONF" 2>/dev/null
  touch "$RELOAD" 2>/dev/null
}

(
  i=0
  while [ "$(getprop sys.boot_completed)" != "1" ] && [ $i -lt 180 ]; do sleep 2; i=$((i+1)); done
  sleep 10
  n=0
  while true; do
    if [ $((n % 4)) -eq 0 ]; then
      ensure_a11y
      ensure_tidal
    fi
    if ! pidof $PKG >/dev/null 2>&1; then
      am start-foreground-service -n $PKG/.OverlayService >/dev/null 2>&1
    fi
    n=$((n + 1))
    sleep 15
  done
) &
