#!/usr/bin/env bash
set -euo pipefail

for setting in WAR3_KEYSTORE_BASE64 WAR3_STORE_PASS WAR3_KEY_PASS; do
  if [[ -z "${!setting:-}" ]]; then
    echo "::error::Missing signing secret: ${setting}. See docs/signing.md."
    exit 1
  fi
done

umask 077
mkdir -p keystore
printf '%s' "$WAR3_KEYSTORE_BASE64" | base64 --decode > keystore/war3-release.jks
test -s keystore/war3-release.jks
echo 'Restored fixed War3 signing key.'
