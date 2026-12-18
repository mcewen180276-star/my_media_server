#!/usr/bin/env bash
set -euo pipefail
umask 077
mkdir -p "$HOME/MyMediaServer-signing"
cd "$HOME/MyMediaServer-signing"
if [[ -e media.p12 ]]; then echo "Existing signing key found. Do not replace it."; exit 1; fi
password="$(openssl rand -hex 20)"
keytool -genkeypair -keystore media.p12 -storetype PKCS12 -storepass "$password" -keypass "$password" -alias media -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=My Media Server"
openssl base64 -A -in media.p12 > MEDIA_SIGNING_KEY.txt
printf '%s' "$password" > MEDIA_KEY_PASSWORD.txt
echo "Created private signing files in $PWD. Back up securely; NEVER upload these files to GitHub."
echo "Set the contents of the two .txt files as repository Actions secrets with the matching names."
