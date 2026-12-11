#!/bin/bash
# Baja el motor de Acestream (parte cerrada) de la APK oficial "Ace Stream Core"
# y deja en android/motor/ lo que la APK necesita. No se sube al repositorio.
# Uso: descargar-motor.sh armv7 [x86 ...]
# Enlaces oficiales: https://docs.acestream.net/products/
set -eu
cd "$(dirname "$0")"
rm -rf motor && mkdir -p motor/jniLibs motor/assets/engine
for arq in "${@:-armv7}"; do
  case $arq in armv7) abi=armeabi-v7a;; x86) abi=x86;; *) echo "arquitectura desconocida: $arq"; exit 1;; esac
  apk="/tmp/acestream-core-$arq.apk"
  curl -fsSL -m 600 -A "Mozilla/5.0" -o "$apk" -w "$arq: %{url_effective}\n" \
    "https://download.acestream.media/products/android/acestream-core/$arq/latest"
  rm -rf /tmp/motor-x && mkdir /tmp/motor-x
  unzip -q "$apk" "lib/$abi/libpyembedded.so" "lib/$abi/libpython38.so" "lib/$abi/libc++_shared.so" \
    "assets/engine/*" -d /tmp/motor-x
  mkdir -p "motor/jniLibs/$abi"
  cp /tmp/motor-x/lib/$abi/*.so "motor/jniLibs/$abi/"
  cp /tmp/motor-x/assets/engine/${abi}_private_py.zip /tmp/motor-x/assets/engine/${abi}_private_res.zip \
     /tmp/motor-x/assets/engine/public_res.zip motor/assets/engine/
done
find motor -type f -printf '%s\t%p\n'
