#!/usr/bin/env bash
# Makes the key that every release of the app is signed with, and gives it to GitHub. Run it once, on your own computer.
#
#   scripts/make-release-key.sh [FOLDER]      the key goes into this folder, normally your home folder
#
# Android only updates an app when the new version has the same signature. So keep the two files that this makes, in a
# place that you back up and that nobody else can read. Without them there are no more updates, and with them anybody could
# make an app that passes for yours.
set -euo pipefail

REPO=dan-petty/accessibiliTV
folder=${1:-$HOME}
key=$folder/accessibilitv-release-key.p12
password_file=$folder/accessibilitv-release-key-password.txt

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

command -v openssl >/dev/null || fail "This needs openssl."
[ -d "$folder" ] || fail "There is no folder $folder."
for file in "$key" "$password_file"; do
    [ ! -e "$file" ] || fail "$file is there already. A new key would put an end to updates, so nothing has changed."
done

umask 077
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
openssl rand -hex 32 >"$work/password"
openssl req -x509 -newkey rsa:4096 -sha256 -days 14600 -nodes -subj /CN=accessibiliTV -keyout "$work/key" -out "$work/certificate" 2>/dev/null
openssl pkcs12 -export -name accessibilitv -inkey "$work/key" -in "$work/certificate" -passout "file:$work/password" -out "$work/release.p12"
mv "$work/release.p12" "$key"
mv "$work/password" "$password_file"
echo "Made $key and $password_file."

if command -v gh >/dev/null && gh auth status >/dev/null 2>&1; then
    base64 <"$key" | tr -d '\n' | gh secret set RELEASE_KEY --repo "$REPO"
    tr -d '\n' <"$password_file" | gh secret set RELEASE_KEY_PASSWORD --repo "$REPO"
    echo "GitHub has both now, and nobody can read them there."
else
    base64 <"$key" | tr -d '\n' >"$folder/accessibilitv-release-key-as-text.txt"
    cat <<TEXT

Now give both to GitHub. Open https://github.com/$REPO/settings/secrets/actions and add two secrets:
  RELEASE_KEY            everything in $folder/accessibilitv-release-key-as-text.txt
  RELEASE_KEY_PASSWORD   everything in $password_file
Then delete $folder/accessibilitv-release-key-as-text.txt.
TEXT
fi

cat <<TEXT

To release a version, for example 0.1.0:
  git tag v0.1.0
  git push origin v0.1.0
A few minutes later it is at https://github.com/$REPO/releases
TEXT
