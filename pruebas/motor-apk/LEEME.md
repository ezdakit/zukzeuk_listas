# Prueba: motor de Acestream dentro de una APK propia

Prueba de concepto, no es la app. Comprueba si el motor oficial de Acestream
(los ficheros cerrados que usa su código abierto `acestream-engine-android`)
arranca dentro de una APK nuestra, sin la app de Acestream instalada.

- `descargar.sh`: baja `libpyembedded.so` y los zips de Python de acestream.org a `motor/` (no se suben al repositorio).
- `app/`: APK mínima. Desempaqueta el motor, atiende sus llamadas RPC y lo arranca en el puerto 6878.
- `probar.sh`: con un emulador encendido, instala la APK y prueba canales de `ezdakit.m3u`.
- Lo lanza `.github/workflows/prueba-motor-apk.yml`.
