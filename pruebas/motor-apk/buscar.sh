#!/bin/bash
# Exploración: busca enlaces oficiales a la APK actual del motor de Acestream.
for u in https://acestream.org/ https://acestream.org/downloads https://acestream.org/products \
         https://docs.acestream.net/products/ https://docs.acestream.net/ \
         https://download.acestream.media/android/ https://download.acestream.media/ \
         https://acestream.media/ ; do
  code=$(curl -sSL -m 30 -A "Mozilla/5.0" -o /tmp/p.html -w '%{http_code} %{url_effective}' "$u" 2>&1)
  echo "== $u -> $code ($(stat -c %s /tmp/p.html 2>/dev/null) bytes)"
  grep -oiE 'href="[^"]*(apk|android)[^"]*"' /tmp/p.html | sort -u | head -30
done
