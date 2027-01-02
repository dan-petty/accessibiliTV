#!/usr/bin/env bash
# Puts accessibiliTV on a TV and allows everything it needs, from a computer in the same network.
#
#   scripts/setup-tv.sh 192.168.1.50              install the newest release
#   scripts/setup-tv.sh 192.168.1.50 my.apk       install this file instead
#   scripts/setup-tv.sh 192.168.1.50 --check      change nothing, only say how things stand
#
# The address is in the network settings of the TV. Leave it out if the TV is already connected to adb.
set -euo pipefail

RELEASE=https://github.com/dan-petty/accessibiliTV/releases/latest/download/accessibilitv.apk
APP=com.danielpetty.accessibilitv
GUARD=$APP.guard.GuardService
SESSIONS=$APP.guard.SessionListener

say() { printf '%s\n' "$*"; }
fail() {
    printf '\n%s\n' "$*" >&2
    exit 1
}
gone() {
    local hint=''
    [ "$user" = 0 ] || hint=" If that does not help, change to the main profile of the TV first."
    fail "The TV does not answer any more. Run this again.$hint"
}
usage() { sed -n '2,8s/^# \{0,1\}//p' "$0" 2>/dev/null || say "Usage: setup-tv.sh [ADDRESS] [FILE.apk | --check]"; }

# Runs one line on the TV. Without /dev/null, adb would swallow whatever is left of this script.
tv() { adb -s "$tv" shell "$1" </dev/null 2>/dev/null | tr -d '\r'; }

# The same, and ends the script if the connection breaks. An older adb then ends as if all were well, so what comes back has
# to show that it is complete. Without that, a TV that is gone would seem to lack everything. The TV may refuse the line,
# unless that ends in "|| exit 1".
answer() {
    local all
    all=$(tv "$1; echo =end=") || true
    has "$all" =end= || gone
    printf '%s' "${all%=end=*}"
}
quietly() { answer "$1" >/dev/null; }
setting() {
    local value
    value=$(answer "settings get $1 $2") || exit 1
    [ "$value" = null ] || printf '%s' "$value"
}

find_adb() {
    command -v adb >/dev/null || fail "This needs Google's \"adb\". Install it, then run this again:
  macOS     brew install android-platform-tools
  Ubuntu    sudo apt install adb curl
  Windows   winget install Google.PlatformTools
If your Mac does not know \"brew\", download the file for the Mac from
  https://developer.android.com/tools/releases/platform-tools
and unpack it. Then type this, and run the script again in the same window:
  export PATH=\"\$HOME/Downloads/platform-tools:\$PATH\""
}

find_tv() {
    if [ -n "$address" ]; then
        case $address in *:*) tv=$address ;; *) tv=$address:5555 ;; esac
        # An old adb takes a connection that broke for one that still works, and looks for the TV only every ten seconds.
        adb disconnect "$tv" </dev/null >/dev/null 2>&1 || true
        adb connect "$tv" </dev/null >/dev/null 2>&1 || true
    else
        local all
        all=$(adb devices </dev/null | awk 'NR > 1 && NF >= 2 { print $1 }')
        case $(printf '%s' "$all" | grep -c .) in
            0) fail "No TV is connected. Give its address, for example: setup-tv.sh 192.168.1.50" ;;
            1) tv=$all ;;
            *) fail "Several devices are connected. Give the address of the TV." ;;
        esac
    fi
    local state
    state=$(adb -s "$tv" get-state </dev/null 2>&1 | tr -d '\r') || true
    case $state in
        device) ;;
        *unauthorized*) fail "Look at the TV: it asks whether this computer may connect. Choose \"Always allow\", then run this again." ;;
        *) fail "The TV does not answer at $tv.
1. On the TV, open Settings > System > About and press OK seven times on \"Android TV OS build\".
   On some TVs it is Settings > Device Preferences > About, and the line is called \"Build\".
2. Go back, open Developer options and switch on \"USB debugging\" (or \"Network debugging\").
3. If there is \"Wireless debugging\", open it, choose \"Pair device with pairing code\", and run
     adb pair ADDRESS:PORT CODE
   with what the TV shows. Then run this again with the address and port at the top of that page.
   If adb does not know \"pair\", it is too old. Unpack the one from
     https://developer.android.com/tools/releases/platform-tools
   into this folder, and write PATH=./platform-tools:\$PATH in front of both commands." ;;
    esac
    # Without an address, it may just as well be a phone that is charging.
    if [ -z "$address" ]; then
        local features
        features=$(answer 'pm list features')
        has "$features" android.software.leanback || fail "The device that is connected is not a TV. Give the address of the TV, for example: setup-tv.sh 192.168.1.50"
    fi
    say "TV: $(tv 'getprop ro.product.manufacturer') $(tv 'getprop ro.product.model'), Android $(tv 'getprop ro.build.version.release')"
    # Some TVs keep apps and permissions of each profile apart. This is about the one in front, so commands that would mean
    # the first one or all of them have to say so.
    user=$(answer 'am get-current-user')
    case $user in '' | *[!0-9]*) user=0 ;; esac
    [ "$user" = 0 ] || say "Another profile than the main one is in front, so this is only about that one. It has the number $user."
}

# A test build can be installed next to a release, but two guards would hold everything down twice.
find_app() {
    local all
    all=$(answer "pm list packages --user $user $APP || exit 1")
    all=$(printf '%s\n' "$all" | sed 's/^package://' | grep -E "^$APP(\.debug)?$") || all=
    case $(printf '%s' "$all" | grep -c .) in
        0) app= ;;
        1) app=$all ;;
        *) fail "Both a release and a test build are installed. Remove one of them first:
  adb -s $tv uninstall $APP.debug" ;;
    esac
}

install_app() {
    if [ -z "$apk" ]; then
        folder=$(mktemp -d)
        trap 'rm -rf "$folder"' EXIT
        apk=$folder/accessibilitv.apk
        say "Downloading the newest release ..."
        # The curl of macOS ends with another code than the rest when there is no such file, so this asks for the answer itself.
        local answer
        answer=$(curl -fsSL --retry 3 -w '%{http_code}' -o "$apk" "$RELEASE") || case $answer in
            404) fail "There is no release to download. Give the file to install instead: setup-tv.sh ${address:-ADDRESS} accessibilitv.apk" ;;
            *) fail "The download did not work, see above. Run this again." ;;
        esac
    fi
    say "Installing ..."
    local result
    result=$(adb -s "$tv" install -r "$apk" </dev/null 2>&1) || true
    case $result in
        *Success*) ;;
        '') gone ;;
        *UPDATE_INCOMPATIBLE* | *signatures*)
            fail "The app on the TV was signed with another key, so this one cannot replace it. Removing it also removes its settings:
  adb -s $tv uninstall ${app:-$APP}
Then run this again." ;;
        *VERSION_DOWNGRADE*) fail "The TV already has a newer version." ;;
        *) fail "The TV did not install it: $(printf '%s' "$result" | tail -n 1)" ;;
    esac
    find_app
    [ -n "$app" ] || fail "That file does not contain this app."
}

# Android puts all accessibility services into one setting, and the others have to stay in it.
guards_of_others() {
    local all
    all=$(answer "settings get secure enabled_accessibility_services || exit 1") || exit 1
    printf '%s\n' "$all" | tr ':' '\n' | grep -v -e "^$app/" -e '^null$' | paste -s -d : - || true
}

allow() {
    say "Allowing what it needs ..."
    # Some TCL sets do not start it otherwise. Every TV knows only one of the two names, or none.
    quietly "appops set $app AUTO_START allow"
    quietly "appops set $app APP_AUTO_START allow"
    # Android 14 refuses the guard if the app was first installed from a file on the TV.
    quietly "appops set $app ACCESS_RESTRICTED_SETTINGS allow"
    # For subtitles, Android would otherwise ask for the sound of other apps after every restart.
    quietly "appops set $app PROJECT_MEDIA allow"
    quietly "cmd appops write-settings"
    # Android 11 and 12 only let an app look after its protection once an hour if nobody has opened it for some days.
    quietly "dumpsys deviceidle whitelist +$app"
    quietly "pm grant --user $user $app android.permission.RECORD_AUDIO"
    # From Android 13 on, an app needs this to say on the screen that the protection has stopped. Older versions do not know it.
    quietly "pm grant --user $user $app android.permission.POST_NOTIFICATIONS"
    quietly "pm grant --user $user $app android.permission.WRITE_SECURE_SETTINGS"
    # Lets it read where Android sends the sound of each app, and when the TV shows one of its own channels or HDMI inputs.
    # Without this, every app has to be checked by hand, and nothing may warn of channels and inputs.
    quietly "pm grant --user $user $app android.permission.DUMP"
    quietly "cmd notification allow_listener $app/$SESSIONS"
    # Surround sound would go past the protection. The first line is for Android 13 and later, the second for the rest.
    quietly "cmd audio set-encoded-surround-mode 1"
    local surround others
    surround=$(setting global encoded_surround_output)
    [ "$surround" = 1 ] || quietly "settings put global encoded_surround_output 1"

    say "Switching the protection on ..."
    others=$(guards_of_others)
    # Off and on again, because Android may have given up a guard that is on already. The TV gets that as one line, and goes on
    # with it when the connection breaks. Otherwise the protection could stay off, and nobody would notice.
    local off="settings delete secure enabled_accessibility_services"
    [ -z "$others" ] || off="settings put secure enabled_accessibility_services '$others'"
    quietly "trap '' HUP; $off; sleep $PAUSE; settings put secure enabled_accessibility_services '${others:+$others:}$app/$GUARD'; settings put secure accessibility_enabled 1"
    sleep "$PAUSE"
    quietly "am start -n $app/$APP.ui.MainActivity"
    sleep "$PAUSE"
}

line() {
    if [ "$1" = yes ]; then say "  [ok]      $2"; else
        say "  [missing] $2${3:+. $3}"
        missing=yes
    fi
}

is() { if "$@"; then echo yes; else echo no; fi; }
has() { [[ $1 == *"$2"* ]]; }

# What $permissions, Android's report about the app, says about this one for the profile in front: true, false, or nothing if
# this Android does not know it. Android writes it below the name of each profile, or adds the number of a profile to the line
# wherever it differs from the first one.
granted() {
    printf '%s\n' "$permissions" | awk -v name="android.permission.$1:" -v user="$user" '
        $1 == "User" { elsewhere = $2 != user ":" }
        $1 == name && !elsewhere && (!/userId=/ || $0 ~ ("userId=" user "$")) { granted = $2 }
        END { gsub(/granted=|,/, "", granted); print granted }'
}
may() { [ "$(granted "$1")" = true ]; }

# What the guard says about itself. Its process alone proves nothing, because the access to notifications lives in it as well.
# Right after a start it has not said anything yet, and while it builds its effect again, it says that it does not work.
guard_says() {
    local said='' try
    for try in 1 2 3 4; do
        said=$(answer "dumpsys activity service $app/$GUARD") || exit 1
        if has "$said" GuardStatus && ! has "$said" coverage=NOT_WORKING; then break; fi
        [ "$try" = 4 ] || sleep "$PAUSE"
    done
    printf '%s' "$said"
}

check() {
    [ -n "$app" ] || fail "The app is not installed on this TV."
    missing=
    local permissions guards guard listeners surround subtitles sound
    permissions=$(answer "dumpsys package $app")
    guards=$(setting secure enabled_accessibility_services)
    guard=$(guard_says)
    listeners=$(setting secure enabled_notification_listeners)
    surround=$(setting global encoded_surround_output)
    subtitles=$(answer "appops get $app PROJECT_MEDIA")
    sound=$(answer "dumpsys media.audio_policy")
    say ""
    say "$app $(printf '%s\n' "$permissions" | sed -n 's/^ *versionName=//p' | head -n 1)"
    local how="The TV did not keep it. Switch it on in the accessibility settings of the TV."
    [ -z "$only_check" ] || how="The TV may have dropped it. Run this without --check."
    line "$(is has "$guards" "$app/")" "Protection switched on" "$how"
    line "$(is has "$guard" GuardStatus)" "Protection running" "Switch it off and on again in the accessibility settings of the TV."
    if has "$guard" coverage=NOT_WORKING; then
        line no "Loud sounds are held down" "This TV does not accept the sound effect. The first page of the app says more."
    elif has "$guard" enabled=false; then
        line no "Loud sounds are held down" "Somebody has switched that off in the app. Switch it on there, on the page \"Protection\"."
    fi
    line "$(is may RECORD_AUDIO)" "May see how loud the TV is"
    line "$(is has "$listeners" "$app/")" "May recognise advertisements"
    line "$(is may WRITE_SECURE_SETTINGS)" "May switch itself back on"
    if [ "$(granted POST_NOTIFICATIONS)" = false ]; then
        say "  [note]    It cannot say on the screen when the protection has stopped. Allow its notifications in the settings of the TV"
    fi
    line "$(is test "$surround" = 1)" "Surround sound off" "Set it to \"None\" or \"Never\" in the sound settings of the TV."
    local apps
    if may DUMP; then
        say "  [ok]      Sees by itself what goes past the protection"
        apps="Now play something in each app that you use. The page \"Apps\" in accessibiliTV shows which ones are protected."
    else
        say "  [note]    It cannot see by itself what goes past the protection"
        apps="Now open the app on the TV, choose \"Apps\" and check the sound of each app that you use."
    fi
    if has "$subtitles" "PROJECT_MEDIA: allow"; then
        say "  [ok]      Subtitles stay allowed"
    else
        say "  [note]    If you switch subtitles on, the TV asks for permission after every restart"
    fi
    # The report is long, and grep stops at the first hit. In a pipe, that would look like a failure.
    if grep -qiE 'msd|ms12' <<<"$sound"; then
        say ""
        say "This device processes Dolby sound itself, and then nothing can hold it down. If its sound settings have \"Dolby audio processing\", switch that off."
    fi
    say ""
    if [ -n "$missing" ]; then
        say "Something is missing, see above."
        return 1
    fi
    say "All set. $apps"
    say "Restart the TV once, also by pulling the plug, and run this with --check afterwards. Some TVs forget."
}

main() {
    address='' apk='' only_check='' tv='' app='' user=0
    PAUSE=${PAUSE:-3}
    for word in "$@"; do
        case $word in
            --check) only_check=yes ;;
            -h | --help) usage && exit ;;
            -*) usage && exit 2 ;;
            *.apk) apk=$word ;;
            *) address=$word ;;
        esac
    done
    [ -z "$apk" ] || [ -f "$apk" ] || fail "There is no file $apk. If it is in another folder, say so, for example ~/Downloads/${apk##*/}"
    find_adb
    find_tv
    find_app
    if [ -z "$only_check" ]; then
        install_app
        allow
    fi
    check
}

# In one piece, so that it also works when it is piped into bash.
main "$@"
