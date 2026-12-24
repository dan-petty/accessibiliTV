#!/bin/sh
# Makes a code for one TV and shows what has to be entered there.
set -eu
cd "$(dirname "$0")"
# shellcheck source=/dev/null
. ./.env

# Prints one request to LocalAI in the form that curl reads from a file.
request() {
    printf 'silent\nfail-with-body\ncookie ""\nurl http://127.0.0.1:8080%s\njson %s\n' "$1" "$2"
}

# The first account owns LocalAI. For an account that is there already, LocalAI reports success and changes nothing.
# The requests go through a pipe, because every user of this computer can read the arguments of a command.
owner="{\"email\":\"owner@localhost\",\"password\":\"$OWNER_PASSWORD\"}"
answer=$({
    request /api/auth/register "$owner"
    echo next
    request /api/auth/login "$owner"
    echo next
    request /api/client/pairing-codes '{"name":"TV","features":["client_self","client_inference"],"allModels":true}'
} | docker compose exec -T localai curl --show-error --fail-early --config -) || {
    echo "LocalAI did not make a code. README.md explains its answer: $answer" >&2
    exit 1
}
code=$(echo "$answer" | sed -n 's/.*"code":"\([^"]*\)".*/\1/p')

# Only looks up which of its addresses this computer would use. Nothing is sent.
address=$(ip -4 route get 1.1.1.1 2>/dev/null | sed -n 's/.* src \([0-9.]*\).*/\1/p')
subtitles=$(docker compose port subtitles 8080)
localai=$(docker compose port localai 8080)

cat <<TEXT

To connect a TV, enter this in accessibiliTV:

  Address     ${address:-the address of this computer in your home network}
  Subtitles   port ${subtitles##*:}, password $SUBTITLES_PASSWORD
  Sounds      port ${localai##*:}, code $code

The code works once and only for ten minutes. For another one, run ./pair.sh again.
TEXT
