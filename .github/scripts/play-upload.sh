#!/usr/bin/env bash
# Sends Pause.aab to Google Play internal testing.
# Needs the GitHub secret PLAY_SERVICE_ACCOUNT_JSON (a Google service account key).
# Uses only curl, openssl and jq, which GitHub's runner already has.
set -euo pipefail

PKG="app.pauseamoment"
TRACK="internal"
AAB="${1:-Pause.aab}"
API="https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$PKG"
UPLOAD="https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/$PKG"

if [ -z "${PLAY_JSON:-}" ]; then
  echo "::notice::No Play key yet (secret PLAY_SERVICE_ACCOUNT_JSON), so the upload to Google Play was skipped."
  exit 0
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
printf '%s' "$PLAY_JSON" > "$work/sa.json"
jq -r .private_key "$work/sa.json" > "$work/key.pem"
EMAIL="$(jq -r .client_email "$work/sa.json")"

b64() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
now=$(date +%s)
header=$(printf '{"alg":"RS256","typ":"JWT"}' | b64)
claims=$(jq -cn --arg iss "$EMAIL" --argjson iat "$now" --argjson exp "$((now + 3600))" \
  '{iss:$iss, scope:"https://www.googleapis.com/auth/androidpublisher", aud:"https://oauth2.googleapis.com/token", iat:$iat, exp:$exp}' | b64)
sig=$(printf '%s.%s' "$header" "$claims" | openssl dgst -sha256 -sign "$work/key.pem" | b64)

TOKEN=$(curl -sS https://oauth2.googleapis.com/token \
  --data-urlencode "grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer" \
  --data-urlencode "assertion=$header.$claims.$sig" | jq -r '.access_token // empty')
if [ -z "$TOKEN" ]; then echo "::error::Google did not accept the Play key."; exit 1; fi
echo "::add-mask::$TOKEN"
AUTH="Authorization: Bearer $TOKEN"

call() { # method url [curl args...] -> prints body, fails on HTTP error
  local m="$1" u="$2"; shift 2
  local out code
  out=$(curl -sS -X "$m" -H "$AUTH" -w '\n%{http_code}' "$@" "$u")
  code="${out##*$'\n'}"; out="${out%$'\n'*}"
  if [ "$code" -ge 300 ]; then echo "$out" >&2; return 1; fi
  printf '%s' "$out"
}

EDIT=$(call POST "$API/edits" -H 'Content-Type: application/json' -d '{}' | jq -r .id)
echo "Uploading $AAB ..."
VC=$(call POST "$UPLOAD/edits/$EDIT/bundles?uploadType=media" \
  -H 'Content-Type: application/octet-stream' --data-binary "@$AAB" | jq -r .versionCode)
echo "Play got version code $VC"

release() {
  jq -cn --arg t "$TRACK" --arg vc "$VC" --arg s "$1" '{track:$t, releases:[{versionCodes:[$vc], status:$s}]}'
}
if ! call PUT "$API/edits/$EDIT/tracks/$TRACK" -H 'Content-Type: application/json' -d "$(release completed)" > /dev/null 2> "$work/err"; then
  if grep -qi 'draft' "$work/err"; then
    echo "Play only takes drafts for this app, so this goes in as a draft release."
    call PUT "$API/edits/$EDIT/tracks/$TRACK" -H 'Content-Type: application/json' -d "$(release draft)" > /dev/null
  else
    cat "$work/err" >&2; exit 1
  fi
fi
call POST "$API/edits/$EDIT:commit" > /dev/null
echo "::notice::Version code $VC is on Google Play internal testing."
