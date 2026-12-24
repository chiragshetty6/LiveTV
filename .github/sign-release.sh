#!/usr/bin/env bash
set -euo pipefail
: "${TV_SIGNING_KEY:?Add the TV_SIGNING_KEY Actions secret before signing}"
tools="${ANDROID_HOME:?}/build-tools/34.0.0"
dir=app/build/outputs/apk/release
meta="$dir/output-metadata.json"
code=$(jq -er '.elements[0].versionCode' "$meta")
name=$(jq -er '.elements[0].versionName' "$meta")
[[ $code =~ ^[1-9][0-9]*$ && $name =~ ^[0-9]{1,9}\.[0-9]{1,9}(\.[0-9]{1,9})?$ ]]
[[ $(jq -er '.applicationId' "$meta") == com.chiragshety.livetv ]]
if [[ ${GITHUB_REF_TYPE:-} == tag && ${GITHUB_REF_NAME:-} != "v$name" ]]; then
    echo "Tag and Android versionName differ." >&2
    exit 1
fi
mkdir -p dist
key=$(mktemp)
trap 'rm -f "$key"' EXIT
printf '%s' "$TV_SIGNING_KEY" | base64 --decode > "$key"
unset TV_SIGNING_KEY
apk="dist/ChiragShettyLiveTV-$code.apk"
"$tools/apksigner" sign --key "$key" --cert release-cert.pem --out "$apk" "$dir/app-release-unsigned.apk"
"$tools/apksigner" verify --print-certs "$apk" > "$dir/signature.txt"
expected=$(openssl x509 -in release-cert.pem -outform der | sha256sum | cut -d' ' -f1)
grep -Fqx "Signer #1 certificate SHA-256 digest: $expected" "$dir/signature.txt"
"$tools/zipalign" -c 4 "$apk"
digest=$(sha256sum "$apk" | cut -d' ' -f1)
size=$(stat -c %s "$apk")
(( size > 0 && size <= 104857600 ))
jq -n --argjson code "$code" --arg name "$name" --argjson size "$size" --arg digest "$digest" \
  '{versionCode:$code,versionName:$name,size:$size,sha256:$digest}' > dist/update.json
if [[ -n ${GITHUB_OUTPUT:-} ]]; then
    echo "tag=v$name" >> "$GITHUB_OUTPUT"
    echo "apk=$apk" >> "$GITHUB_OUTPUT"
fi
