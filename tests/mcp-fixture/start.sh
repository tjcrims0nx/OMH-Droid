#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
certdir="$1"
mkdir -p "$certdir"
umask 077
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -sha256 -subj /CN=OMH-CI-CA \
  -addext basicConstraints=critical,CA:TRUE -addext keyUsage=critical,keyCertSign,cRLSign \
  -keyout "$certdir/ca.key" -out "$certdir/ca.pem" >/dev/null 2>&1
openssl req -newkey rsa:2048 -nodes -subj /CN=omh-ci-fixture.invalid \
  -keyout "$certdir/server.key" -out "$certdir/server.csr" >/dev/null 2>&1
printf '%s\n' 'basicConstraints=critical,CA:FALSE' 'keyUsage=critical,digitalSignature,keyEncipherment' \
  'extendedKeyUsage=serverAuth' 'subjectAltName=IP:127.0.0.1' > "$certdir/server.ext"
openssl x509 -req -in "$certdir/server.csr" -CA "$certdir/ca.pem" -CAkey "$certdir/ca.key" \
  -CAcreateserial -out "$certdir/server.pem" -days 1 -sha256 -extfile "$certdir/server.ext" >/dev/null 2>&1
openssl x509 -in "$certdir/ca.pem" -outform DER | base64 -w0 > "$certdir/ca.b64"
python3 "$root/seed-evidence.py" "$certdir/evidence.db"
sha256sum "$certdir/evidence.db" > "$certdir/evidence.sha256"
OMJB_DB_PATH="$certdir/evidence.db" nohup node "$root/server.mjs" "$certdir/server.key" "$certdir/server.pem" > "$certdir/server.log" 2>&1 &
pid=$!
printf '%s\n' "$pid" > "$certdir/server.pid"
for attempt in {1..30}; do
  if curl --cacert "$certdir/ca.pem" -fsS https://127.0.0.1:18443/health; then exit 0; fi
  kill -0 "$pid" 2>/dev/null || break
  sleep 1
done
cat "$certdir/server.log"
kill "$pid" 2>/dev/null || true
exit 1
