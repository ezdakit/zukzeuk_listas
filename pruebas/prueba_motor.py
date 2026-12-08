"""Prueba del comprobador de ids de Acestream con el motor local.

Uso:  python prueba_motor.py [elcano.json] [num_ids]
Necesita el motor de Acestream arrancado (http://127.0.0.1:6878).
Por cada id abre la sesión unos segundos, mira peers y velocidad y la cierra.
"""
import json
import sys
import time
import urllib.request

MOTOR = "http://127.0.0.1:6878"
ESPERA = 25  # segundos máximos por id


def get(url, timeout=15):
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return json.loads(r.read().decode())


def comprobar(h):
    try:
        r = get(f"{MOTOR}/ace/getstream?id={h}&format=json", timeout=30)
    except Exception as e:
        return "error", 0, 0, str(e)
    if r.get("error"):
        return "error", 0, 0, r["error"]
    stat, cmd = r["response"]["stat_url"], r["response"]["command_url"]
    peers = vel = 0
    estado = "?"
    try:
        t0 = time.time()
        while time.time() - t0 < ESPERA:
            s = get(stat).get("response") or {}
            estado = s.get("status", "?")
            peers = max(peers, s.get("peers") or 0)
            vel = max(vel, s.get("speed_down") or 0)
            if peers > 0 and vel > 0:
                break
            time.sleep(2)
    finally:
        try:
            get(f"{cmd}?method=stop")
        except Exception:
            pass
    return ("OK" if peers > 0 and vel > 0 else "CAIDO"), peers, vel, estado


def main():
    fichero = sys.argv[1] if len(sys.argv) > 1 else "elcano.json"
    n = int(sys.argv[2]) if len(sys.argv) > 2 else 5
    try:
        print("Motor:", get(f"{MOTOR}/webui/api/service?method=get_version")["result"]["version"])
    except Exception as e:
        sys.exit(f"No responde el motor en {MOTOR}: {e}")
    canales = json.load(open(fichero, encoding="utf-8"))["hashes"][:n]
    for c in canales:
        t = time.time()
        res, peers, vel, extra = comprobar(c["hash"])
        print(f"{res:5}  peers={peers:<3} {vel:>5} KB/s  {time.time() - t:4.0f}s  {c['hash'][:8]}  {c['title']}  ({extra})")


if __name__ == "__main__":
    main()
