# Tools for the phone page

The page that opens on the phone is
[page.html](../../main/resources/com/danielpetty/accessibilitv/connect/phone/page.html). It can be edited without any
tools. The tools here rebuild the encryption inside it and try the page in a real browser. They need Node 20.19 or later
and JDK 21 on Linux or macOS, and they are not part of the Gradle build.

```bash
cd connect/src/test/js
npm ci --ignore-scripts
```

This installs exactly the versions in `package-lock.json` and stops when the hash of a package does not match.

## Rebuild the encryption

Browsers lend their own AES only to pages that came over HTTPS, so this page brings one along: `aes-gcm.js`, built from
[@noble/ciphers](https://github.com/paulmillr/noble-ciphers).

```bash
node build-cipher.js
git diff --exit-code ../../main
```

The second command shows nothing when the file in the repository is what these sources produce. To move to another
version, change `package.json`, run `npm install --ignore-scripts`, rebuild, check the page as described below, and
update `app/src/main/assets/THIRD_PARTY_NOTICES.md`.

## Check the page

```bash
npx playwright install chromium
node check-phone-page.js
```

This starts the TV's side for real, uses the page like a person would, in light and dark, and compares what arrives. It
leaves a picture of every state in `connect/build/phone-page`. Look at them after every change to the page.
