#!/usr/bin/env bash
# Runs make-release-key.sh with a stand-in for gh, which keeps the secrets in files.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/bin" "$work/home"

cat >"$work/bin/gh" <<'GH'
#!/usr/bin/env bash
# $GITHUB/refuses names what this GitHub does not do.
case "$1 $2" in
    "auth status") [ "$(cat "$GITHUB/refuses" 2>/dev/null)" != login ] ;;
    "secret set") cat >"$GITHUB/given" && [ "$(cat "$GITHUB/refuses" 2>/dev/null)" != "$3" ] && mv "$GITHUB/given" "$GITHUB/$3" ;;
    *) exit 2 ;;
esac
GH
chmod +x "$work/bin/gh"
export PATH="$work/bin:$PATH"
key=$work/home/accessibilitv-release-key.p12
password=$work/home/accessibilitv-release-key-password.txt
as_text=$work/home/accessibilitv-release-key-as-text.txt

name=''
begin() {
    name=$1
    export GITHUB=$work/github
    rm -rf "$GITHUB" "$as_text" && mkdir "$GITHUB"
}
wrong() {
    printf 'FAILED: %s: %s\n--- output\n%s\n' "$name" "$1" "$out" >&2
    exit 1
}
run() { if out=$("$here/make-release-key.sh" "$work/home" 2>&1); then code=0; else code=$?; fi; }
ends_with() { [ "$code" = "$1" ] || wrong "ended with $code, not $1"; }
says() { [[ $out == *"$1"* ]] || wrong "does not say \"$1\""; }
github_has_both() {
    [ "$(cat "$GITHUB/RELEASE_KEY_PASSWORD" 2>/dev/null)" = "$(cat "$password")" ] || wrong "GitHub has no password, or another one"
    base64 -d <"$GITHUB/RELEASE_KEY" | cmp -s - "$key" || wrong "GitHub has no key, or another one"
}

begin "a new key"
run
ends_with 0
says "GitHub has both now"
github_has_both
[ ! -e "$as_text" ] || wrong "left the key behind as text"
owner=$(openssl pkcs12 -in "$key" -passin "file:$password" -nokeys 2>/dev/null | openssl x509 -noout -subject -checkend 1000000000) || wrong "the key does not open, or does not last"
[[ $owner == *accessibiliTV* ]] || wrong "the key belongs to $owner"
[ "$(stat -c %a "$key" "$password" | sort -u)" = 600 ] || wrong "others can read the key"
before=$(cksum "$key" "$password")

begin "the same key once more"
run
ends_with 0
says "is there already"
github_has_both

begin "nobody has logged in to GitHub"
echo login >"$GITHUB/refuses"
run
ends_with 0
says "add two secrets"
base64 -d <"$as_text" | cmp -s - "$key" || wrong "the text is not the key"

begin "GitHub takes only one of them"
echo RELEASE_KEY_PASSWORD >"$GITHUB/refuses"
run
ends_with 0
says "add two secrets"
[ "$before" = "$(cksum "$key" "$password")" ] || wrong "changed the key"

begin "one file is lost"
mv "$password" "$work/lost"
run
ends_with 1
says "Only one of these two files is there"
[ ! -e "$password" ] || wrong "made a new password"

echo "All checks of make-release-key.sh passed."
