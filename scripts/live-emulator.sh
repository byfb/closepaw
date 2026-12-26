#!/usr/bin/env bash
# Reopen the dedicated interactive sign-in device without resetting any app data.
set -euo pipefail
umask 077

name=ClosePawLive
port=5582
serial=emulator-$port
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}
adb="$sdk/platform-tools/adb"
emulator="$sdk/emulator/emulator"
if [[ ! -x $emulator || ! -x $adb ]]; then
    echo "Set ANDROID_HOME to the Android SDK with emulator and platform-tools." >&2
    exit 1
fi
if ! "$emulator" -list-avds | grep -Fxq "$name"; then
    echo "Cannot find $name. Check ANDROID_AVD_HOME before creating a new profile." >&2
    exit 1
fi
device() { "$adb" -s "$serial" "$@"; }
is_live() { device emu avd name 2>/dev/null | tr -d '\r' | grep -Fxq "$name"; }
if ! "$adb" devices | awk 'NR>1 {print $1}' | grep -Fxq "$serial"; then
    args=(-avd "$name" -port "$port" -no-snapshot -no-boot-anim)
    if [[ $(uname) == Darwin ]]; then
        # Launch independently of the terminal. Remove the job when the window closes.
        label=local.closepaw.live-emulator
        launchctl submit -l "$label" -o /dev/null -e /dev/null -- /bin/bash -c \
            '"$@"; launchctl remove "$0"' "$label" /usr/bin/env ANDROID_HOME="$sdk" \
            ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}" "$emulator" "${args[@]}"
    else
        nohup "$emulator" "${args[@]}" </dev/null >/dev/null 2>&1 &
    fi
    for ((i = 0; i < 90; i++)); do
        is_live && break
        sleep 1
    done
fi
if ! is_live; then
    echo "Expected $name on $serial. Check for another emulator on this port." >&2
    exit 1
fi
for ((i = 0; i < 120; i++)); do
    if [[ $(device shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]]; then
        is_live || exit 1
        if [[ $# == 1 && -f $1 ]]; then
            device install --no-incremental -r "$1"
        elif [[ $# != 0 ]]; then
            echo "Usage: $0 [path/to/compatible.apk]" >&2
            exit 1
        fi
        echo "$name ready on $serial"
        device shell input keyevent KEYCODE_WAKEUP
        if device shell pm path ai.closepaw | grep -q '^package:'; then
            device shell am start -n ai.closepaw/.app.MainActivity
        fi
        # Starting an Android activity doesn't bring an existing Mac window forward.
        if [[ $(uname) == Darwin ]]; then
            pid=$(/usr/sbin/lsof -nP -iTCP:"$port" -sTCP:LISTEN -t | head -1 || true)
            if [[ $pid =~ ^[0-9]+$ ]]; then
                /usr/bin/osascript -l JavaScript -e "ObjC.import('AppKit');
                    const app = $.NSRunningApplication.runningApplicationWithProcessIdentifier($pid);
                    app.unhide; app.activateWithOptions(3);" >/dev/null || true
            fi
        fi
        exit 0
    fi
    sleep 1
done
echo "Timed out waiting for $name to boot." >&2
exit 1
