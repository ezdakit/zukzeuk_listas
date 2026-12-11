#!/bin/bash
# Saca el motor (ficheros cerrados) de las APK oficiales actuales de Acestream,
# enlazadas en https://docs.acestream.net/products/ . Nada de esto se sube al repo.
set -u
cd "$(dirname "$0")"
mkdir -p descargas motor/jniLibs motor/assets/engine
for prod in "android/acestream-core" "acestream-engine/android"; do
  for arq in x86 armv7; do
    nombre="$(echo $prod | tr / _)_$arq.apk"
    if [ "$prod" = "acestream-engine/android" ]; then url="https://download.acestream.media/products/acestream-engine/android/$arq/latest"
    else url="https://download.acestream.media/products/android/acestream-core/$arq/latest"; fi
    code=$(curl -sSL -m 300 -A "Mozilla/5.0" -o "descargas/$nombre" -w '%{http_code} %{url_effective}' "$url")
    echo "== $nombre: $code, $(stat -c %s descargas/$nombre) bytes"
    unzip -l "descargas/$nombre" > "descargas/$nombre.lista" 2>&1 || { head -c 300 "descargas/$nombre"; echo; continue; }
    grep -E " (lib/|assets/)" "descargas/$nombre.lista" | awk '{print $1, $4}' | grep -vE "assets/(fonts|images|webui)/" | head -40
    aapt=$(ls $ANDROID_HOME/build-tools/*/aapt 2>/dev/null | tail -1)
    [ -n "$aapt" ] && $aapt dump badging "descargas/$nombre" 2>/dev/null | grep -E "^package|sdkVersion|targetSdk|native-code"
  done
done
# Para la prueba usamos el motor de la APK "acestream-engine" (si no, la "core").
for arq in x86 armv7; do
  for base in acestream-engine_android_$arq.apk android_acestream-core_$arq.apk; do
    f=descargas/$base; [ -s "$f" ] || continue
    rm -rf /tmp/x && mkdir /tmp/x && unzip -q -o "$f" -d /tmp/x 2>/dev/null || continue
    so=$(find /tmp/x/lib -name 'libpyembedded.so' | head -1)
    [ -n "$so" ] || { echo "$base: sin libpyembedded.so"; continue; }
    echo "$base: usaremos $(find /tmp/x/lib -name '*.so' | wc -l) librerías de $(dirname $so) y assets/engine: $(ls /tmp/x/assets/engine 2>/dev/null | tr '\n' ' ')"
    abi=$(basename "$(dirname "$so")")
    mkdir -p motor/jniLibs/$abi
    cp /tmp/x/lib/$abi/*.so motor/jniLibs/$abi/
    cp -r /tmp/x/assets/engine/. motor/assets/engine/ 2>/dev/null || true
    break
  done
done
echo "---- motor/ ----"; find motor -type f | xargs ls -l | awk '{print $5, $9}'
[ -n "$(find motor -name libpyembedded.so)" ]
