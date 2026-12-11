#!/bin/bash
# Descarga los ficheros cerrados del motor (los mismos que usa el script
# bootstrap_acestream_engine.sh del repositorio oficial acestream-engine-android).
set -u
cd "$(dirname "$0")"
BASE="acestream.org/downloads/bintray/android/acestream-engine"
fallos=0
bajar() { # ruta_remota destino
  mkdir -p "$(dirname "$2")"
  for esquema in https http; do
    code=$(curl -sSL -m 120 -o "$2" -w '%{http_code}' "$esquema://$BASE/$1" || echo "000")
    if [ "$code" = "200" ] && [ -s "$2" ]; then
      echo "OK   $1 ($(stat -c %s "$2") bytes, $esquema)"
      return 0
    fi
  done
  echo "FALLO $1 (HTTP $code)"
  rm -f "$2"
  fallos=$((fallos+1))
}
bajar common/assets/public_res.zip motor/assets/engine/public_res.zip
for a in armv7:armeabi-v7a x86:x86; do
  d=${a%%:*}; abi=${a##*:}
  bajar "$d/assets/${abi}_private_py.zip"  "motor/assets/engine/${abi}_private_py.zip"
  bajar "$d/assets/${abi}_private_res.zip" "motor/assets/engine/${abi}_private_res.zip"
  bajar "$d/jni/libpyembedded.so"          "motor/jniLibs/$abi/libpyembedded.so"
done
echo "Fallos: $fallos"
for z in motor/assets/engine/*.zip; do
  [ -f "$z" ] || continue
  echo "== $z: $(unzip -l "$z" | tail -1)"
  unzip -l "$z" | awk 'NR>3{print $4}' | grep -v '^$' | head -15
done
[ -f motor/jniLibs/x86/libpyembedded.so ] && file motor/jniLibs/*/libpyembedded.so
exit $fallos
