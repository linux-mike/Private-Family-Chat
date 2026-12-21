#!/usr/bin/env bash
# Offers a signed release of the app on your server: as the download on the invitation page and as the update every
# phone finds by itself. Build it first (./gradlew :app:assembleRelease), then:
#   deploy/publish-app.sh [path/to/app-release.apk]
# The server only hands the file out. It must be signed with the same key as the app already on the phones —
# Android refuses anything else.
set -euo pipefail
cd "$(dirname "$0")/.."
. ./dev-env.sh
[ -f deploy/deploy.env ] && . deploy/deploy.env
HOST="${FC_SSH_HOST:?set FC_SSH_HOST in deploy/deploy.env (see deploy/deploy.sh)}"
SSH="ssh -o BatchMode=yes -o ClearAllForwardings=yes $HOST"
APK="${1:-app/build/outputs/apk/release/app-release.apk}"
[ -f "$APK" ] || { echo "no such file: $APK (build it with ./gradlew :app:assembleRelease)"; exit 1; }

TOOLS=$(ls -d "${ANDROID_HOME:?ANDROID_HOME is not set}"/build-tools/* | sort -V | tail -1)
"$TOOLS/apksigner" verify "$APK" >/dev/null || { echo "$APK is not signed"; exit 1; }
BADGING=$("$TOOLS/aapt2" dump badging "$APK")
CODE=$(sed -n "1s/.*versionCode='\([0-9]*\)'.*/\1/p" <<<"$BADGING")
NAME=$(sed -n "1s/.*versionName='\([^']*\)'.*/\1/p" <<<"$BADGING")
[[ "$CODE" =~ ^[0-9]+$ && "$NAME" =~ ^[0-9A-Za-z.-]{1,32}$ ]] || { echo "could not read the version of $APK"; exit 1; }
grep -q "application-debuggable" <<<"$BADGING" && { echo "$APK is a debug build; publish a release"; exit 1; }
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
SIZE=$(stat -c %s "$APK")

OLD=$($SSH 'sed -n "s/.*\"versionCode\":\([0-9]*\).*/\1/p" /opt/familychat/app/version.json 2>/dev/null || true' < /dev/null)
if [ -n "$OLD" ] && [ "$CODE" -lt "$OLD" ]; then echo "the server already offers a newer version (code $OLD > $CODE)"; exit 1; fi

TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
printf '{"versionCode":%s,"versionName":"%s","sha256":"%s","size":%s}\n' "$CODE" "$NAME" "$SHA" "$SIZE" > "$TMP/version.json.new"
# The server in its container reads this folder as another user.
$SSH 'mkdir -p /opt/familychat/app && chmod 755 /opt/familychat/app' < /dev/null
rsync -a -e "ssh -o BatchMode=yes -o ClearAllForwardings=yes" "$APK" "$HOST:/opt/familychat/app/familychat.apk.new"
rsync -a -e "ssh -o BatchMode=yes -o ClearAllForwardings=yes" "$TMP/version.json.new" "$HOST:/opt/familychat/app/version.json.new"
# The file first, its description second: in between the server offers nothing rather than something half new.
OFFERED=$($SSH 'cd /opt/familychat/app && chmod 644 familychat.apk.new version.json.new && mv -f familychat.apk.new familychat.apk && mv -f version.json.new version.json
  curl -sS "http://127.0.0.1:$(grep "^FC_HOST_PORT=" ../.env | cut -d= -f2)/v1/app/release" || true' < /dev/null)
# Copied is not offered: only the server's own answer says that phones will find it.
if ! grep -q "\"sha256\":\"$SHA\"" <<<"$OFFERED"; then
  echo "The files are on the machine, but the server does not offer them. It answered: ${OFFERED:-nothing}"
  echo "Is the server running the current version (deploy/deploy.sh), with the folder ./app mounted and readable?"
  exit 1
fi
echo "published $NAME (code $CODE, $SIZE bytes) — the server offers it"
