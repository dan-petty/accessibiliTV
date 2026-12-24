#!/bin/sh
# Prepares this computer, starts everything and connects a TV. Running it again is safe: what is there already stays.
set -eu
cd "$(dirname "$0")"

# Leaves out letters and digits that look alike, because one of the passwords is typed on a TV. Of 1,000 random bytes, more than
# 100 are left, and only 16 are needed.
random_password() {
    head -c 1000 /dev/urandom | LC_ALL=C tr -dc 'abcdefghjkmnpqrstuvwxyz23456789' | head -c 16
}

# Adds a line unless the setting is there. It begins with a line break, because an edited file may not end with one.
set_once() {
    grep -q "^$1=" .env || printf '\n%s=%s\n' "$1" "$2" >>.env
}

touch .env
chmod 600 .env
set_once SUBTITLES_PASSWORD "$(random_password)"
set_once OWNER_PASSWORD "$(random_password)"
set_once SUBTITLES_MODEL nemotron-en
set_once SUBTITLES_RIGHT_CONTEXT 1
# shellcheck source=/dev/null
. ./.env

echo "Preparing the subtitles. The model is about 0.7 GB."
docker compose build
docker compose run --rm subtitles pull "$SUBTITLES_MODEL"
echo "Preparing the names of sounds. The model is about 1.1 GB."
docker compose run --rm localai models install parakeet-cpp-bundle-standard
echo "Starting both. This can take a few minutes."
docker compose up --detach --wait

./pair.sh
