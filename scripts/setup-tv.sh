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
gone() { fail "The TV does not answer any more. Run this again."; }
usage() { sed -n '2,8s/^# \{0,1\}//p' "$0" 2>/dev/null || say "Usage: setup-tv.sh [ADDRESS] [FILE.apk | --check]"; }

# Runs one line on the TV. Without /dev/null, adb would swallow whatever is left of this script.
tv() { adb -s "$tv" shell "$1" </dev/null 2>/dev/null | tr -d '\r'; }
quietly() { tv "$1" >/dev/null || true; }
setting() {
    local value
    value=$(tv "settings get $1 $2") || value=
    [ "$value" = null ] || printf '%s' "$value"
}

find_adb() {
    command -v adb >/dev/null || fail "This needs Google's \"adb\". Install it, then run this again:
  macOS     brew install android-platform-tools
  Ubuntu    sudo apt install adb curl
  Windows   winget install Google.PlatformTools"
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
    [ -n "$address" ] || has "$(tv 'pm list features')" android.software.leanback || fail "The device that is connected is not a TV. Give the address of the TV, for example: setup-tv.sh 192.168.1.50"
    say "TV: $(tv 'getprop ro.product.manufacturer') $(tv 'getprop ro.product.model'), Android $(tv 'getprop ro.build.version.release')"
}

# A test build can be installed next to a release, but two guards would hold everything down twice.
find_app() {
    local all
    # Without --user, Android 13 and 14 ask for every user of the TV and give up at the first one that forbids debugging.
    all=$(tv "pm list packages --user 0 $APP && echo =end=") || gone
    has "$all" =end= || gone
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
    # An older adb ends as if all were well when the connection breaks, so the answer has to show that it is complete.
    all=$(tv "settings get secure enabled_accessibility_services && echo =end=") || gone
    has "$all" =end= || gone
    printf '%s\n' "$all" | tr ':' '\n' | grep -v -e "^$app/" -e '^null$' -e '^=end=$' | paste -s -d : - || true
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
    quietly "pm grant $app android.permission.RECORD_AUDIO"
    quietly "pm grant $app android.permission.WRITE_SECURE_SETTINGS"
    # Lets it read where Android sends the sound of each app. Without this, every app has to be checked by hand.
    quietly "pm grant $app android.permission.DUMP"
    quietly "cmd notification allow_listener $app/$SESSIONS"
    # Surround sound would go past the protection. The first line is for Android 13 and later, the second for the rest.
    quietly "cmd audio set-encoded-surround-mode 1"
    [ "$(setting global encoded_surround_output)" = 1 ] || quietly "settings put global encoded_surround_output 1"

    say "Switching the protection on ..."
    local others
    others=$(guards_of_others)
    if [ -n "$others" ]; then
        quietly "settings put secure enabled_accessibility_services '$others'"
    else
        quietly "settings delete secure enabled_accessibility_services"
    fi
    sleep "$PAUSE"
    quietly "settings put secure enabled_accessibility_services '${others:+$others:}$app/$GUARD'"
    quietly "settings put secure accessibility_enabled 1"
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

# What the guard says about itself. Its process alone proves nothing, because the access to notifications lives in it as well.
# Right after a start it has not said anything yet, and while it builds its effect again, it says that it does not work.
guard_says() {
    local said='' try
    for try in 1 2 3 4; do
        said=$(tv "dumpsys activity service $app/$GUARD") || said=
        if has "$said" GuardStatus && ! has "$said" coverage=NOT_WORKING; then break; fi
        [ "$try" = 4 ] || sleep "$PAUSE"
    done
    printf '%s' "$said"
}

check() {
    [ -n "$app" ] || fail "The app is not installed on this TV."
    missing=
    local permissions
    permissions=$(tv "dumpsys package $app") || gone
    say ""
    say "$app $(printf '%s\n' "$permissions" | sed -n 's/^ *versionName=//p' | head -n 1)"
    local how="The TV did not keep it. Switch it on in the accessibility settings of the TV."
    [ -z "$only_check" ] || how="The TV may have dropped it. Run this without --check."
    line "$(is has "$(setting secure enabled_accessibility_services)" "$app/")" "Protection switched on" "$how"
    local guard
    guard=$(guard_says)
    line "$(is has "$guard" GuardStatus)" "Protection running" "Switch it off and on again in the accessibility settings of the TV."
    if has "$guard" coverage=NOT_WORKING; then
        line no "Loud sounds are held down" "This TV does not accept the sound effect. The first page of the app says more."
    elif has "$guard" enabled=false; then
        say "  [note]    Somebody has switched the protection off in the app, on the page \"Protection\""
    fi
    line "$(is has "$permissions" "android.permission.RECORD_AUDIO: granted=true")" "May see how loud the TV is"
    line "$(is has "$(setting secure enabled_notification_listeners)" "$app/")" "May recognise advertisements"
    line "$(is has "$permissions" "android.permission.WRITE_SECURE_SETTINGS: granted=true")" "May switch itself back on"
    line "$(is test "$(setting global encoded_surround_output)" = 1)" "Surround sound off" "Set it to \"None\" or \"Never\" in the sound settings of the TV."
    local apps
    if has "$permissions" "android.permission.DUMP: granted=true"; then
        say "  [ok]      Sees by itself which apps go past the protection"
        apps="Now play something in each app that you use. The page \"Apps\" in accessibiliTV shows which ones are protected."
    else
        say "  [note]    It cannot see by itself which apps go past the protection"
        apps="Now open the app on the TV, choose \"Apps\" and check the sound of each app that you use."
    fi
    if has "$(tv "appops get $app PROJECT_MEDIA")" "PROJECT_MEDIA: allow"; then
        say "  [ok]      Subtitles stay allowed"
    else
        say "  [note]    If you switch subtitles on, the TV asks for permission after every restart"
    fi
    # The report is long, and grep stops at the first hit. In a pipe, that would look like a failure.
    if grep -qiE 'msd|ms12' <<<"$(tv "dumpsys media.audio_policy")"; then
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
    address='' apk='' only_check='' tv='' app=''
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
