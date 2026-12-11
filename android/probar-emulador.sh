#!/bin/bash
# Prueba en emulador (Actions): instala la APK, comprueba que el motor arranca
# dentro de ella y que el reproductor abre canales reales de elcano.json.
set -u
APK="$1"; LISTA="$2"; PKG=io.github.ezdakit.kiroltv
adb install -r "$APK" || { echo "RESULTADO: no se instala la APK"; exit 1; }
adb logcat -c
adb shell am start -n $PKG/.Principal
adb forward tcp:6878 tcp:6878
ok=0
for i in $(seq 1 40); do
  sleep 5
  if curl -s -m 4 "http://127.0.0.1:6878/webui/api/service?method=get_version" | grep -q version; then
    echo "Motor responde tras $((i*5)) s"; ok=1; break
  fi
done
if [ $ok = 0 ]; then
  adb logcat -d -s KirolMotor:* AndroidRuntime:* DEBUG:* | tail -60
  echo "RESULTADO: el motor no arranca"; exit 1
fi
bueno=""
for id in $(python3 -c "import json,sys;[print(h['hash']) for h in json.load(open(sys.argv[1]))['hashes'][:8]]" "$LISTA"); do
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -d "acestream://$id" >/dev/null
  for i in $(seq 1 45); do
    sleep 2
    if adb logcat -d -s KirolReproductor:I | grep -q "Reproduciendo"; then bueno=$id; break; fi
  done
  adb logcat -d -s KirolReproductor:* | tail -6
  if [ -n "$bueno" ]; then
    sleep 20
    echo "Tras 20 s más:"; adb logcat -d -s KirolReproductor:* | grep -c "Error del reproductor" | sed 's/^/errores del reproductor: /'
    adb shell dumpsys media.player 2>/dev/null | grep -iE "video|codec" | head -5
    break
  fi
  adb shell input keyevent KEYCODE_BACK; sleep 3
done
adb shell input keyevent KEYCODE_BACK; sleep 3
curl -s -m 4 "http://127.0.0.1:6878/webui/api/service?method=get_version" | grep -q version && echo "El motor sigue en marcha al salir del reproductor"
if [ -n "$bueno" ]; then echo "RESULTADO: OK, el reproductor de la APK muestra el canal $bueno"
else adb logcat -d -s KirolMotor:* | tail -20; echo "RESULTADO: ningún canal se llegó a reproducir"; exit 1; fi
