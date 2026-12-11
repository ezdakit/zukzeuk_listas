#!/bin/bash
# Diagnóstico: decompila la parte Java de la APK oficial para ver cómo arranca el motor.
set -u
cd "$(dirname "$0")"
curl -sSL -o /tmp/jadx.zip https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip
rm -rf /tmp/jadx && mkdir /tmp/jadx && unzip -q /tmp/jadx.zip -d /tmp/jadx
/tmp/jadx/bin/jadx -q -d /tmp/dec descargas/android_acestream-core_x86.apk >/dev/null 2>&1 || true
f=$(grep -rl "class PyEmbedded" /tmp/dec/sources | head -1)
echo "==== $f"; cat "$f"
echo "==== usos de PYTHONHOME / runScript / AP_PORT"
grep -rn "PYTHONHOME\|PYTHONPATH\|AP_PORT\|AP_HANDSHAKE\|new PyEmbedded\|\.start(\b" /tmp/dec/sources --include=*.java | grep -v "^.*android/support\|androidx" | head -30
f2=$(grep -rl "new PyEmbedded" /tmp/dec/sources | head -1)
echo "==== $f2 (alrededor de new PyEmbedded)"; grep -n -B5 -A25 "new PyEmbedded" "$f2" | head -80
echo "==== métodos Rpc"; f3=$(grep -rl "class PyRpcModule" /tmp/dec/sources | head -1); grep -n "public .*(" "$f3" | head -60
