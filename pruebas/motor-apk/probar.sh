#!/bin/bash
# Se ejecuta con el emulador ya arrancado: instala la APK, arranca el motor y
# prueba el puerto 6878 con canales reales de ezdakit.m3u.
set -u
APK="$1"; LISTA="$2"; PKG=io.github.ezdakit.pruebamotor
OUT=resultado; mkdir -p $OUT
adb install -r -g "$APK" || { echo "RESULTADO: no se instala la APK"; exit 1; }
adb logcat -c
adb shell am start -n $PKG/.Principal
adb forward tcp:6878 tcp:6878
ok=0
for i in $(seq 1 60); do
  sleep 5
  v=$(curl -s -m 5 "http://127.0.0.1:6878/webui/api/service?method=get_version" || true)
  if [ -n "$v" ]; then echo "Motor responde tras $((i*5)) s: $v"; ok=1; break; fi
done
adb logcat -d -s PruebaMotor:* > $OUT/logcat-prueba.txt
adb logcat -d > $OUT/logcat-todo.txt
adb shell cat /sdcard/Android/data/$PKG/files/acestream.log > $OUT/acestream.log 2>/dev/null || true
adb shell cat /sdcard/Android/data/$PKG/files/acestream_std.log > $OUT/std.log 2>/dev/null || true
echo "---- log de la app ----"; grep -v "\] \|RPC " $OUT/logcat-prueba.txt | head -60
echo "---- RPC llamadas ----"; grep "RPC " $OUT/logcat-prueba.txt | cut -c1-200 | sort | uniq | head -40
echo "---- salida del motor (últimas) ----"; grep "\[motor\]" $OUT/logcat-prueba.txt | tail -40
echo "---- acestream.log (últimas) ----"; tail -40 $OUT/acestream.log
echo "---- acestream_std.log (últimas) ----"; tail -40 $OUT/std.log
echo "---- ficheros del motor ----"; adb shell run-as $PKG sh -c 'cd files; ls; ls python python/bin python/lib 2>/dev/null | head -40' 
if [ $ok = 0 ]; then
  echo "---- crash ----"; adb logcat -d -b crash | tail -80
  echo "---- proceso de la app ----"; pid=$(grep -m1 "PruebaMotor" $OUT/logcat-prueba.txt | awk '{print $3}'); grep -E " $pid | DEBUG |AndroidRuntime|libc  " $OUT/logcat-todo.txt | grep -v PruebaMotor | tail -60
  echo "---- errores del sistema ----"; grep -iE "pyembedded|fatal|denied|avc:" $OUT/logcat-todo.txt | tail -30
  echo "RESULTADO: el motor NO responde en el puerto 6878"; exit 1
fi
echo "---- probar canales ----"
probados=0; bueno=""
for id in $(grep -o 'id=[0-9a-f]\{40\}' "$LISTA" | cut -d= -f2 | awk '!v[$0]++' | head -8); do
  probados=$((probados+1))
  curl -s -m 75 -o $OUT/trozo.ts "http://127.0.0.1:6878/ace/getstream?id=$id" || true
  t=$(stat -c %s $OUT/trozo.ts 2>/dev/null || echo 0)
  echo "canal $id: $t bytes en 75 s"
  if [ "$t" -gt 500000 ]; then bueno=$id; break; fi
done
if [ -n "$bueno" ]; then
  head -c 188 $OUT/trozo.ts | xxd | head -2
  m=$(curl -s -m 60 "http://127.0.0.1:6878/ace/manifest.m3u8?id=$bueno" | head -c 400)
  echo "manifest.m3u8: $m"
  echo "RESULTADO: OK, el motor dentro de la APK reproduce el canal $bueno"
else
  tail -30 $OUT/acestream.log
  echo "RESULTADO: el motor arranca pero ninguno de $probados canales dio vídeo"
fi
