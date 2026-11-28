#!/usr/bin/env bash
# Frame Google TV Launcher — Setup and Restore Script
# Usage:
#   ./scripts/setup-tv.sh [--yes | --skip-cleanup] <TV_IP[:PORT]> [APK_PATH]
#   ./scripts/setup-tv.sh --restore <TV_IP[:PORT]>
#
#   --yes           Accepts default answers for optional TV cleanup without prompting.
#   --skip-cleanup  Skips the optional TV cleanup step completely.
#   --restore       Re-enables the stock launcher, packages disabled by this script,
#                   and previous screensaver settings.
#
# Cleanup list: scripts/tv-cleanup.txt
#
# Note: TV system OTA updates may re-enable the stock launcher (launcherx /
# setupwraith); if that happens, simply run this script again.

set -euo pipefail

FRAME_PKG="app.frame.launcher"
DREAM_COMPONENT="$FRAME_PKG/app.frame.launcher.ui.screensaver.FrameDreamService"
LAUNCHERX_PKG="com.google.android.apps.tv.launcherx"
SETUPWRAITH_PKG="com.google.android.tungsten.setupwraith"
CLEANUP_FILE="$(dirname "$0")/tv-cleanup.txt"
KEY_PKGS="frame_disabled_packages"
KEY_SAVER="frame_prev_screensaver"

usage() {
  echo "Usage:" >&2
  echo "  $0 [--yes | --skip-cleanup] <TV_IP[:PORT]> [APK_PATH]" >&2
  echo "  $0 --restore <TV_IP[:PORT]>" >&2
  exit 2
}

RESTORE=0
CLEANUP="ask"
while [[ "${1:-}" == --* ]]; do
  case "$1" in
    --restore) RESTORE=1 ;;
    --yes) CLEANUP="default" ;;
    --skip-cleanup) CLEANUP="skip" ;;
    --help|-h) usage ;;
    *) echo "Unknown option: $1" >&2; usage ;;
  esac
  shift
done

if [[ -z "${1:-}" ]]; then
  echo "Error: TV IP address is required." >&2
  usage
fi

TARGET="$1"
[[ "$TARGET" != *:* ]] && TARGET="${TARGET}:5555"
if [[ -n "${2:-}" ]]; then
  APK_PATH="$2"
elif [[ -f "app/build/outputs/apk/release/app-release.apk" ]]; then
  APK_PATH="app/build/outputs/apk/release/app-release.apk"
elif [[ -f "frame.apk" ]]; then
  APK_PATH="frame.apk"
else
  APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
fi

adb connect "$TARGET" >/dev/null
ADB="adb -s $TARGET"
# </dev/null: prevent adb shell from consuming loop stdin
sh_() { $ADB shell "$@" </dev/null | tr -d '\r'; }
gset() { local v; v=$(sh_ settings get global "$1"); [[ "$v" == "null" ]] && v=""; printf '%s' "$v"; }

if [[ "$RESTORE" -eq 1 ]]; then
  echo "Restoring stock Google TV home screen ($TARGET)..."
  sh_ pm enable "$SETUPWRAITH_PKG" >/dev/null
  sh_ pm enable "$LAUNCHERX_PKG" >/dev/null

  pkgs=$(gset "$KEY_PKGS")
  if [[ -n "$pkgs" ]]; then
    echo "Re-enabling packages disabled during cleanup..."
    for p in ${pkgs//,/ }; do sh_ pm enable --user 0 "$p" >/dev/null && echo "  enabled: $p"; done
    sh_ settings delete global "$KEY_PKGS" >/dev/null
  fi

  saver=$(gset "$KEY_SAVER")
  if [[ -n "$saver" ]]; then
    if [[ "$saver" == *"|"* ]]; then
      IFS='|' read -r s_en s_comp s_sleep <<<"$saver"
      [[ -n "$s_en" && "$s_en" != "null" ]] && sh_ settings put secure screensaver_enabled "$s_en"
      if [[ -n "$s_comp" && "$s_comp" != "null" ]]; then
        sh_ settings put secure screensaver_components "$s_comp"
      else
        sh_ settings delete secure screensaver_components >/dev/null || true
      fi
      if [[ -n "$s_sleep" && "$s_sleep" != "null" ]]; then
        sh_ settings put secure screensaver_activate_on_sleep "$s_sleep"
      elif [[ "$s_sleep" == "null" ]]; then
        sh_ settings delete secure screensaver_activate_on_sleep >/dev/null || true
      fi
    else
      IFS=, read -r s_en s_sleep s_dock <<<"$saver"
      sh_ settings put secure screensaver_enabled "$s_en"
      sh_ settings put secure screensaver_activate_on_sleep "$s_sleep"
      sh_ settings put secure screensaver_activate_on_dock "$s_dock"
    fi
    sh_ settings delete global "$KEY_SAVER" >/dev/null
    echo "Screensaver settings restored."
  fi

  sh_ monkey -p "$LAUNCHERX_PKG" -c android.intent.category.HOME 1 >/dev/null 2>&1 || true
  echo "Done. Stock home screen is active."
  exit 0
fi

if [[ -f "$APK_PATH" ]]; then
  echo "Installing Frame APK: $APK_PATH"
  $ADB install -r "$APK_PATH" </dev/null
else
  echo "APK not found ($APK_PATH); continuing with the already-installed package."
fi

# Must be granted AFTER install so the first-launch permission step is skipped
echo "Granting Watch Next / channel permission (READ_TV_LISTINGS)..."
sh_ pm grant "$FRAME_PKG" android.permission.READ_TV_LISTINGS
echo "Granting wake detection permissions (PACKAGE_USAGE_STATS, SYSTEM_ALERT_WINDOW)..."
sh_ appops set "$FRAME_PKG" GET_USAGE_STATS allow
sh_ appops set "$FRAME_PKG" SYSTEM_ALERT_WINDOW allow

echo "Disabling stock launcher and setup interceptor..."
sh_ pm disable-user --user 0 "$LAUNCHERX_PKG"
sh_ pm disable-user --user 0 "$SETUPWRAITH_PKG"

if [[ -z "$(gset "$KEY_SAVER")" ]]; then
  prev_en=$(sh_ settings get secure screensaver_enabled)
  prev_comp=$(sh_ settings get secure screensaver_components)
  prev_sleep=$(sh_ settings get secure screensaver_activate_on_sleep)
  sh_ settings put global "$KEY_SAVER" "${prev_en}|${prev_comp}|${prev_sleep}"
fi
echo "Configuring system screensaver..."
sh_ settings put secure screensaver_components "$DREAM_COMPONENT"
sh_ settings put secure screensaver_enabled 1
sh_ settings put secure screensaver_activate_on_sleep 1
echo "  screensaver_components=$DREAM_COMPONENT"
echo "  screensaver_enabled=1"
echo "  screensaver_activate_on_sleep=1 (TV timeout preserved)"

# --- Optional TV cleanup --------------------------------------------------
cleanup() {
  [[ -f "$CLEANUP_FILE" ]] || { echo "Cleanup list not found: $CLEANUP_FILE"; return; }
  echo
  echo "Optional TV cleanup (RAM and privacy). Nothing is deleted; --restore reverses all changes."
  local enabled chosen="" line grp def q ans
  enabled=$(sh_ pm list packages -e | sed 's/^package://')

  while IFS= read -r line; do
    [[ "$line" == @* ]] || continue
    IFS='|' read -r grp def q <<<"${line#@}"
    # Skip the prompt if none of this group's packages are enabled on this TV
    local any=0
    while IFS='|' read -r g p _; do
      [[ "$g" == "$grp" ]] && grep -qxF "$p" <<<"$enabled" && any=1
    done < <(grep -v -e '^#' -e '^@' -e '^$' "$CLEANUP_FILE")
    [[ "$any" -eq 1 ]] || continue

    if [[ "$CLEANUP" == "default" ]]; then
      ans="$def"
    else
      local hint="[y/N]"; [[ "$def" == "Y" ]] && hint="[Y/n]"
      read -r -p "  $q $hint " ans </dev/tty || ans=""
      [[ -z "$ans" ]] && ans="$def"
    fi
    [[ "$ans" =~ ^[Yy] ]] && chosen="$chosen $grp"
  done < "$CLEANUP_FILE"

  [[ -n "$chosen" ]] || { echo "  No cleanup selected."; return; }

  local done_pkgs; done_pkgs=$(gset "$KEY_PKGS")
  while IFS='|' read -r g p desc; do
    [[ " $chosen " == *" $g "* ]] || continue
    grep -qxF "$p" <<<"$enabled" || continue
    if sh_ pm disable-user --user 0 "$p" | grep -q 'disabled-user'; then
      echo "  disabled: $p ($desc)"
      [[ ",$done_pkgs," == *",$p,"* ]] || done_pkgs="${done_pkgs:+$done_pkgs,}$p"
    else
      echo "  FAILED to disable: $p"
    fi
  done < <(grep -v -e '^#' -e '^@' -e '^$' "$CLEANUP_FILE")
  if [[ -n "$done_pkgs" ]]; then sh_ settings put global "$KEY_PKGS" "$done_pkgs"; fi
}
[[ "$CLEANUP" == "skip" ]] || cleanup

echo
echo "Starting Frame..."
sh_ am start -n "$FRAME_PKG/.MainActivity" >/dev/null

echo "Setup complete."
echo "To restore everything: $0 --restore $TARGET"
