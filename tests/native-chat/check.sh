#!/usr/bin/env bash
# JDK 17+, Node 22+, OpenSSL. Set HARNESS_DIR, COMPANION_FILE and ANDROID_JSON_JAR
# (an Android-compatible org.json implementation) to trusted local dependencies.
set -euo pipefail
: "${HARNESS_DIR:?}" "${COMPANION_FILE:?}" "${ANDROID_JSON_JAR:?}"
top=$(cd "$(dirname "$0")/../.." && pwd)
d=$(mktemp -d); p=
cleanup(){ if [[ -n "$p" ]];then kill "$p" 2>/dev/null || true;wait "$p" 2>/dev/null || true;fi;rm -rf "$d"; }
trap cleanup EXIT
openssl req -newkey rsa:2048 -x509 -sha256 -days 1 -noenc -subj /CN=localhost -addext subjectAltName=DNS:localhost -keyout "$d/key.pem" -out "$d/cert.pem" >/dev/null 2>&1
keytool -importcert -noprompt -storetype PKCS12 -keystore "$d/trust" -storepass changeit -file "$d/cert.pem" >/dev/null
mkdir -p "$d/classes"
# Gradle builds the actual Kotlin Android sources; this binds the unchanged Java
# socket assertions to those same Kotlin classes and backs them with real HTTPS.
: "${KOTLIN_TEST_CLASSES:?Run this using gradle :app:verifyNativeChatWire}" "${KOTLIN_TEST_CP:?}"
native_cp="$KOTLIN_TEST_CLASSES:$ANDROID_JSON_JAR:$KOTLIN_TEST_CP"
java -m jdk.compiler/com.sun.tools.javac.Main -classpath "$native_cp" -d "$d/classes" "$top/tests/native-chat/NativeChatWireCheck.java" "$top/tests/native-chat/NativeGeminiWireCheck.java" "$top/tests/native-chat/NativeProviderModelsCheck.java"
java -cp "$d/classes:$native_cp" com.openmind.harness.NativeProviderModelsCheck
java -cp "$d/classes:$native_cp" com.openmind.harness.NativeGeminiWireCheck
node "$top/tests/mcp-fixture/verify-gemini-contract.mjs"
node "$top/tests/native-chat/fixture.mjs" "$d" & p=$!
for _ in $(seq 1 150);do [[ -s "$d/urls" ]] && break;kill -0 "$p";sleep .1;done
mapfile -t urls < "$d/urls"
# The desktop JDK restricts a caller-provided Origin; Android permits this same-origin header.
# Enable it only for the local verification JVM. Companion CSRF/origin checks remain mandatory.
java -Dsun.net.http.allowRestrictedHeaders=true -Djavax.net.ssl.trustStore="$d/trust" -Djavax.net.ssl.trustStorePassword=changeit -cp "$d/classes:$native_cp" com.openmind.harness.NativeChatWireCheck "${urls[@]}" "$d/token"
kill "$p"; wait "$p";p=
