#!/usr/bin/env bash
# Runs setup-tv.sh against a pretend TV: a stand-in for adb that keeps the settings of the TV in files.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"

cat >"$work/bin/adb" <<'ADB'
#!/usr/bin/env bash
# Each setting is a file in $TV. $TV/refuses lists commands that this TV does not know, and $TV/breaks those at which the
# connection breaks. Until version 34, adb says nothing about that and ends as if all were well.
APP=com.danielpetty.accessibilitv
put() { mkdir -p "$TV/$(dirname "$1")" && printf '%s' "$2" >"$TV/$1"; }
get() { cat "$TV/$1" 2>/dev/null || true; }
echo "$*" >>"$TV/log"
[ "$1" = -s ] && shift 2
case "$1" in
    connect) echo "connected to $2" && exit ;;
    disconnect) echo "error: no such device '$2'" >&2 && exit 1 ;;
    devices) printf 'List of devices attached\n%s\n' "$(get devices)" && exit ;;
    get-state) if [ -e "$TV/state" ]; then get state >&2 && exit 1; else echo device; fi && exit ;;
    install)
        if [ -e "$TV/install" ]; then get install && exit 1; fi
        put app yes && echo Success && exit ;;
esac
line=$2
is_in() { while read -r start; do [[ -n $start && $line == $start* ]] && return; done < <(get "$1") && return 1; }
# What comes last in a line runs last, and only if the connection is still there.
if [[ $line == *"; echo =end=" ]]; then
    "$0" shell "${line%; echo =end=}" || [[ $line != *"|| exit 1;"* ]] || exit 1
    if ! is_in breaks; then echo =end=; fi
    exit
fi
# When the connection breaks, the TV ends whatever it is doing for this computer, unless that says to ignore it.
if [[ $line == *"; "* ]]; then
    rest="$line; "
    while [ -n "$rest" ]; do
        "$0" shell "${rest%%; *}"
        rest=${rest#*; }
        if is_in breaks && [[ $line != "trap '' HUP; "* ]]; then break; fi
    done
    exit
fi
if is_in refuses; then echo "Unknown command" && exit 255; fi
if is_in breaks; then exit; fi
set -f
# The TV has a shell of its own, which takes the quotes away.
eval "set -- $line"
case "$1 $2" in
    "getprop "*) echo "pretend"$'\r' ;;
    "trap "* | "sleep "*) ;;
    "pm list")
        if [ "$3" = features ]; then
            [ -e "$TV/phone" ] || printf 'feature:android.software.leanback\r\n'
        elif [ -e "$TV/app" ]; then
            printf 'package:%s\r\n' "$APP$(get suffix)"
        fi ;;
    "pm grant")
        # Without the number of a profile, this is about the first one.
        user=0
        if [ "$3" = --user ]; then user=$4 && shift 2; fi
        put "granted/$user/$4" yes ;;
    "appops set") put "appops/$4" "$5" ;;
    "appops get") if [ -e "$TV/appops/$4" ]; then printf '%s: %s\r\n' "$4" "$(get "appops/$4")"; else printf 'No operations.\r\n'; fi ;;
    "cmd appops" | "am start") ;;
    "am get-current-user") get profile | grep . || echo 0 ;;
    "cmd notification") put secure/enabled_notification_listeners "$(get secure/enabled_notification_listeners):$4" ;;
    "cmd audio") put global/encoded_surround_output "$4" ;;
    "settings get") if [ -e "$TV/$3/$4" ]; then get "$3/$4"; else printf null; fi && printf '\r\n' ;;
    "settings delete") rm -f "$TV/$3/$4" ;;
    "settings put") [ "$4" = enabled_accessibility_services ] && [ -e "$TV/forgets" ] || put "$3/$4" "$5" ;;
    "dumpsys activity")
        if [[ $(get secure/enabled_accessibility_services) == *"$APP$(get suffix)/"* ]] && [ "$(get secure/accessibility_enabled)" = 1 ]; then
            [ -e "$TV/guard" ] && get guard || echo "    GuardStatus(enabled=true, coverage=READY, playing=false)"
        else
            echo "No services match: $4"
        fi ;;
    "dumpsys package")
        granted() { [ -e "$TV/granted/$1/android.permission.$2" ] && echo true || echo false; }
        echo "    versionName=1.2.3"
        for name in WRITE_SECURE_SETTINGS DUMP; do
            echo "      android.permission.$name: granted=$(granted 0 $name)"
            [ "$(granted 0 $name)" = "$(granted 10 $name)" ] || echo "      android.permission.$name: granted=$(granted 10 $name), userId=10"
        done
        for user in 0 10; do
            echo "    User $user: installed=true"
            echo "        android.permission.RECORD_AUDIO: granted=$(granted $user RECORD_AUDIO), flags=[ USER_SET]"
            # Only Android 13 and later know this one.
            [ -e "$TV/refuses" ] || echo "        android.permission.POST_NOTIFICATIONS: granted=$(granted $user POST_NOTIFICATIONS), flags=[ USER_SET]"
        done ;;
    "dumpsys media.audio_policy") get audio_policy ;;
    "dumpsys deviceidle") put deviceidle "$4" ;;
    *) echo "The pretend TV does not know: $line" >&2 && exit 255 ;;
esac
ADB
cat >"$work/bin/curl" <<'CURL'
#!/usr/bin/env bash
# Does what $TV/curl says.
# shellcheck disable=SC1091
. "$TV/curl"
CURL
chmod +x "$work/bin/adb" "$work/bin/curl"
export PATH="$work/bin:$PATH" PAUSE=0
touch "$work/app.apk"

name=''
begin() {
    name=$1
    export TV=$work/tv
    rm -rf "$TV" && mkdir -p "$TV"
}
wrong() {
    printf 'FAILED: %s: %s\n--- output\n%s\n--- log\n%s\n' "$name" "$1" "$out" "$(cat "$TV/log")" >&2
    exit 1
}
run() { if out=$("$here/setup-tv.sh" "$@" 2>&1); then code=0; else code=$?; fi; }
ends_with() { [ "$code" = "$1" ] || wrong "ended with $code, not $1"; }
says() { [[ $out == *"$1"* ]] || wrong "does not say \"$1\""; }
holds() { [ "$(cat "$TV/$1" 2>/dev/null)" = "$2" ] || wrong "$1 is \"$(cat "$TV/$1" 2>/dev/null)\", not \"$2\""; }
guard=com.danielpetty.accessibilitv/com.danielpetty.accessibilitv.guard.GuardService

begin "a new TV"
run 192.168.1.50 "$work/app.apk"
ends_with 0
says "All set."
holds secure/enabled_accessibility_services "$guard"
holds secure/accessibility_enabled 1
holds global/encoded_surround_output 1
holds appops/PROJECT_MEDIA allow
holds deviceidle +com.danielpetty.accessibilitv
says "[ok]      Subtitles stay allowed"
says "[ok]      Sees by itself which apps go past the protection"
says "Now play something in each app"
if [[ $out == *"cannot say on the screen"* ]]; then wrong "says that it may not show messages"; fi
grep -q "^connect 192.168.1.50:5555" "$TV/log" || wrong "did not connect"

begin "other services stay, ours is there once"
mkdir -p "$TV/secure"
# shellcheck disable=SC2016
printf 'org.example/.Reader$Inner:com.danielpetty.accessibilitv/.guard.GuardService:org.other/.Keys' >"$TV/secure/enabled_accessibility_services"
run 192.168.1.50:41234 "$work/app.apk"
ends_with 0
# shellcheck disable=SC2016
holds secure/enabled_accessibility_services 'org.example/.Reader$Inner:org.other/.Keys:'"$guard"

begin "an old Android without the newer commands"
printf 'cmd audio\ncmd appops\nappops\n' >"$TV/refuses"
run 192.168.1.50 "$work/app.apk"
ends_with 0
says "asks for permission after every restart"
if [[ $out == *"cannot say on the screen"* ]]; then wrong "misses what this Android does not have"; fi
holds global/encoded_surround_output 1

begin "a TV with the profile of a child in front"
printf 10 >"$TV/profile"
run 192.168.1.50 "$work/app.apk"
ends_with 0
says "All set."
says "It has the number 10."
for permission in RECORD_AUDIO POST_NOTIFICATIONS WRITE_SECURE_SETTINGS DUMP; do holds granted/10/android.permission.$permission yes; done

begin "a TV with the profile of a child in front, which only the first one was set up for"
run 192.168.1.50 "$work/app.apk"
ends_with 0
printf 10 >"$TV/profile"
run 192.168.1.50 --check
ends_with 1
says "[missing] May see how loud the TV is"
says "[missing] May switch itself back on"
says "[note]    It cannot see by itself"

begin "a profile that this computer has no access to"
touch "$TV/app"
printf 10 >"$TV/profile"
printf 'pm list packages\n' >"$TV/refuses"
run 192.168.1.50 --check
ends_with 1
says "change to the main profile of the TV first."

begin "a TV that keeps the reports of Android to itself"
printf 'pm grant --user 0 com.danielpetty.accessibilitv android.permission.DUMP\n' >"$TV/refuses"
run 192.168.1.50 "$work/app.apk"
ends_with 0
says "[note]    It cannot see by itself"
says "check the sound of each app"

begin "a test build"
printf .debug >"$TV/suffix"
run 192.168.1.50 "$work/app.apk"
ends_with 0
holds secure/enabled_accessibility_services "com.danielpetty.accessibilitv.debug/com.danielpetty.accessibilitv.guard.GuardService"

begin "a TV that drops the service"
touch "$TV/forgets"
run 192.168.1.50 "$work/app.apk"
ends_with 1
says "[missing] Protection switched on. The TV did not keep it"
says "Something is missing"

begin "only looking changes nothing"
touch "$TV/app"
run 192.168.1.50 --check
ends_with 1
says "[note]    It cannot say on the screen when the protection has stopped."
says "[missing] Protection switched on. The TV may have dropped it. Run this without --check."
says "[missing] Surround sound off"
if grep -qE "settings (put|delete)|grant|install|am start|appops set|allow_listener|set-encoded|deviceidle" "$TV/log"; then wrong "changed something"; fi

begin "nothing installed yet"
run 192.168.1.50 --check
ends_with 1
says "not installed"

begin "a device that handles Dolby itself"
{ printf 'HwModule: msd\n' && seq 20000; } >"$TV/audio_policy"
run 192.168.1.50 "$work/app.apk"
ends_with 0
says "Dolby audio processing"

begin "a TV that has not agreed yet"
printf 'error: device unauthorized.' >"$TV/state"
run 192.168.1.50 "$work/app.apk"
ends_with 1
says "Look at the TV"

begin "a TV that is off"
printf 'error: device not found' >"$TV/state"
run 192.168.1.50 "$work/app.apk"
ends_with 1
says "does not answer"

begin "a TV that stops answering halfway"
mkdir -p "$TV/secure"
printf org.example/.Reader >"$TV/secure/enabled_accessibility_services"
printf 'settings get secure enabled_accessibility_services\n' >"$TV/refuses"
run 192.168.1.50 "$work/app.apk"
ends_with 1
says "does not answer any more"
holds secure/enabled_accessibility_services org.example/.Reader

a_tv_with_services() {
    begin "$1"
    mkdir -p "$TV/secure"
    printf %s "$2" >"$TV/secure/enabled_accessibility_services"
}
a_tv_with_services "whatever the script says to the TV" org.example/.Reader
run 192.168.1.50 "$work/app.apk"
ends_with 0
# The name of the TV is only there to be read.
sed -n -e 's/; echo =end=$//' -e 's/^-s [^ ]* shell //p' "$TV/log" | grep -v '^getprop' | sort -u >"$work/lines"
[ "$(wc -l <"$work/lines")" -gt 20 ] || wrong "says less than expected"
while read -r line <&3; do
    a_tv_with_services "a connection that breaks without a word at \"$line\"" "org.example/.Reader:$guard"
    printf '%s\n' "$line" >"$TV/breaks"
    run 192.168.1.50 "$work/app.apk"
    ends_with 1
    says "does not answer any more. Run this again."
    if [[ $out == *missing* ]]; then wrong "blames the TV"; fi
    # Neither the screen reader nor a protection that was on before.
    holds secure/enabled_accessibility_services "org.example/.Reader:$guard"
done 3<"$work/lines"

begin "a TV that leaves the guard out, although it is switched on"
printf 'No services match: guard\n' >"$TV/guard"
run 192.168.1.50 "$work/app.apk"
ends_with 1
says "[ok]      Protection switched on"
says "[missing] Protection running"

begin "a TV that does not accept the sound effect"
printf '    GuardStatus(enabled=true, coverage=NOT_WORKING, playing=true)\n' >"$TV/guard"
run 192.168.1.50 "$work/app.apk"
ends_with 1
says "[ok]      Protection running"
says "[missing] Loud sounds are held down"

begin "a protection that somebody has switched off in the app"
printf '    GuardStatus(enabled=false, coverage=READY, playing=true)\n' >"$TV/guard"
run 192.168.1.50 "$work/app.apk"
ends_with 1
says "[missing] Loud sounds are held down. Somebody has switched that off in the app."

begin "a TV that stops answering before anything is known about it"
touch "$TV/app"
printf 'pm list packages\n' >"$TV/refuses"
run 192.168.1.50 --check
ends_with 1
says "does not answer any more"

begin "the newest release"
# shellcheck disable=SC2016
printf 'printf apk >"${@: -2:1}" && printf 200' >"$TV/curl"
run 192.168.1.50
ends_with 0
says "All set."
grep -q "^-s 192.168.1.50:5555 install -r .*/accessibilitv.apk" "$TV/log" || wrong "did not install what it had downloaded"

begin "no release yet"
printf 'echo "curl: (56) The requested URL returned error: 404" >&2; printf 404; exit 56' >"$TV/curl"
run 192.168.1.50
ends_with 1
says "There is no release to download"

begin "a download that breaks off"
printf 'echo "curl: (18) transfer closed" >&2; printf 200; exit 18' >"$TV/curl"
run 192.168.1.50
ends_with 1
says "The download did not work"
if grep -q install "$TV/log"; then wrong "installed half a file"; fi

begin "signed with another key"
printf 'Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match]' >"$TV/install"
run 192.168.1.50 "$work/app.apk"
ends_with 1
says "signed with another key"

begin "the one TV that is connected"
printf 'emulator-5554\tdevice' >"$TV/devices"
run "$work/app.apk"
ends_with 0
grep -q "^-s emulator-5554 install" "$TV/log" || wrong "took another TV"

begin "a phone that is charging"
printf 'phone\tdevice' >"$TV/devices"
touch "$TV/phone"
run "$work/app.apk"
ends_with 1
says "is not a TV"
if grep -q install "$TV/log"; then wrong "installed the app on a phone"; fi

begin "a file that is somewhere else"
run 192.168.1.50 elsewhere.apk
ends_with 1
says "There is no file elsewhere.apk. If it is in another folder, say so, for example ~/Downloads/elsewhere.apk"

begin "two devices"
printf 'one\tdevice\ntwo\tdevice' >"$TV/devices"
run "$work/app.apk"
ends_with 1
says "Several devices"

begin "piped into bash"
out=$(bash -s -- 192.168.1.50 "$work/app.apk" <"$here/setup-tv.sh" 2>&1) && code=0 || code=$?
ends_with 0
says "All set."

echo "All checks of setup-tv.sh passed."
