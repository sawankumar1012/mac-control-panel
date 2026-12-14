#!/bin/bash
# One-time: create a local self-signed code-signing identity so macOS privacy grants
# (Accessibility, Screen Recording) survive rebuilds. Ad-hoc signatures change every build.
set -euo pipefail
NAME="ControlPanel Local"
if security find-certificate -c "$NAME" >/dev/null 2>&1; then echo "Identity exists"; exit 0; fi
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
cat > "$T/cfg" <<CFG
[req]
distinguished_name=dn
x509_extensions=ext
prompt=no
[dn]
CN=$NAME
[ext]
basicConstraints=critical,CA:false
keyUsage=critical,digitalSignature
extendedKeyUsage=critical,codeSigning
CFG
/usr/bin/openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -config "$T/cfg" -keyout "$T/key.pem" -out "$T/cert.pem" 2>/dev/null
/usr/bin/openssl pkcs12 -export -inkey "$T/key.pem" -in "$T/cert.pem" -out "$T/id.p12" -passout pass:cp
security import "$T/id.p12" -k "$HOME/Library/Keychains/login.keychain-db" -P cp -T /usr/bin/codesign
echo "Created identity '$NAME'"
