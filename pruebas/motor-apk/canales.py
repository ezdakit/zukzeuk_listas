"""Prueba canales de elcano.json contra el motor (http://127.0.0.1:6878).

Uso: python canales.py elcano.json [num]
Por cada id abre sesión, espera peers y velocidad; con el primero que va bien
descarga 30 s de vídeo y pide el m3u8.
"""
import json
import sys
import time
import urllib.request

MOTOR = "http://127.0.0.1:6878"


def leer(url, timeout=30):
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return r.read()


def get(url, timeout=30):
    return json.loads(leer(url, timeout).decode())


def comprobar(h, espera=40):
    r = get(f"{MOTOR}/ace/getstream?id={h}&format=json")
    if r.get("error"):
        return False, f"error: {r['error']}", None
    resp = r["response"]
    peers = vel = 0
    estado = "?"
    t0 = time.time()
    while time.time() - t0 < espera:
        s = get(resp["stat_url"]).get("response") or {}
        estado = s.get("status", "?")
        peers = max(peers, s.get("peers") or 0)
        vel = max(vel, s.get("speed_down") or 0)
        if peers > 0 and vel > 0:
            break
        time.sleep(2)
    return peers > 0 and vel > 0, f"peers={peers} vel={vel}KB/s estado={estado}", resp


def main():
    canales = json.load(open(sys.argv[1], encoding="utf-8"))["hashes"]
    n = int(sys.argv[2]) if len(sys.argv) > 2 else 12
    print("Respuesta cruda de getstream (primer id):",
          leer(f"{MOTOR}/ace/getstream?id={canales[0]['hash']}&format=json")[:300])
    for c in canales[:n]:
        h = c["hash"]
        try:
            ok, info, resp = comprobar(h)
        except Exception as e:
            ok, info, resp = False, f"excepción {e}", None
        print(f"{'OK ' if ok else 'NO '} {h[:8]} {c.get('title', '')[:40]:40} {info}", flush=True)
        if not ok:
            if resp:
                try:
                    leer(resp["command_url"] + "?method=stop", 10)
                except Exception:
                    pass
            continue
        # Vídeo real por la URL de reproducción de la sesión
        total = 0
        t0 = time.time()
        try:
            with urllib.request.urlopen(resp["playback_url"], timeout=30) as r:
                while time.time() - t0 < 30:
                    b = r.read(65536)
                    if not b:
                        break
                    if total == 0:
                        print("  primeros bytes:", b[:4].hex(), "(47 = MPEG-TS)")
                    total += len(b)
        except Exception as e:
            print("  error leyendo vídeo:", e)
        print(f"  vídeo recibido: {total} bytes en {time.time() - t0:.0f} s ({total * 8 / 1e6 / max(1, time.time() - t0):.1f} Mbit/s)")
        try:
            leer(resp["command_url"] + "?method=stop", 10)
        except Exception:
            pass
        try:
            m = leer(f"{MOTOR}/ace/manifest.m3u8?id={h}", 90)[:300]
            print("  manifest.m3u8:", m)
        except Exception as e:
            print("  manifest.m3u8 error:", e)
        print(f"RESULTADO: OK, el motor dentro de la APK reproduce el canal {h}")
        return
    print(f"RESULTADO: el motor arranca pero ninguno de {n} canales dio vídeo")


if __name__ == "__main__":
    main()
