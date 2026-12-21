#!/bin/sh
# Installs the freshly built app on a pretend phone (an emulator), opens it, and fails unless its
# first screen shows and stays open. This catches a build that compiles fine but closes as soon
# as it's opened, which the other checks can't see. It doesn't log in to Spotify, so it says
# nothing about listening, clean-up or History.
set -eu

APK="$1"
APP="app.vibecheck"
# Words from the set-up page, which is the first screen of a freshly installed app.
FIRST_SCREEN="Open the Spotify dashboard"

screen_text() {
    adb shell uiautomator dump /sdcard/screen.xml > /dev/null 2>&1 || true
    adb shell cat /sdcard/screen.xml 2> /dev/null || true
}

report_and_fail() {
    echo "::error::$1"
    echo "---- What the app wrote before it closed ----"
    adb logcat -d -b crash | tail -n 80 || true
    echo "---- What was on the screen ----"
    screen_text | tr '>' '>\n' | grep -o 'text="[^"]\+"' || true
    exit 1
}

adb install -r "$APK"
adb logcat -c
adb shell monkey -p "$APP" -c android.intent.category.LAUNCHER 1 > /dev/null

shown=false
tries=0
while [ "$tries" -lt 12 ]; do
    sleep 5
    tries=$((tries + 1))
    if screen_text | grep -q "$FIRST_SCREEN"; then
        shown=true
        break
    fi
done
[ "$shown" = true ] || report_and_fail "VibeCheck's first screen didn't show within a minute of opening it."

# A moment longer, in case something that starts just after the first screen closes the app.
sleep 10
adb shell pidof "$APP" > /dev/null || report_and_fail "VibeCheck closed by itself after opening."
if adb logcat -d -b crash | grep -q "$APP"; then
    report_and_fail "VibeCheck reported a crash after opening."
fi
screen_text | grep -q "$FIRST_SCREEN" || report_and_fail "VibeCheck's first screen went away by itself."

echo "VibeCheck opened and showed its first screen."
