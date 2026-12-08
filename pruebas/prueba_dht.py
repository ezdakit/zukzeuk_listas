"""Prueba: ¿responde la DHT de BitTorrent con peers para los ids de Elcano?

Solo hace consultas get_peers a la DHT. No añade torrents ni descarga datos.
"""
import json
import sys
import time

import libtorrent as lt

ESPERA_ARRANQUE = 60   # segundos para que la DHT tenga nodos
ESPERA_RESPUESTAS = 90  # segundos recogiendo respuestas

elcano = json.load(open("elcano.json"))
ids = [(h["title"], h["hash"]) for h in elcano["hashes"][:8]]
# Control: infohashes del catálogo público de Acestream con availability 1
control = [
    ("CONTROL catálogo DAZN LaLiga", "8a25653a2f774f4ae1062d38a30dcd714d304a3a"),
    ("CONTROL catálogo DAZN F1 HD", "6d325cda6ed591647ef5e91edd043147bce8be30"),
]

ses = lt.session({
    "enable_dht": True,
    "enable_lsd": False,
    "enable_upnp": False,
    "enable_natpmp": False,
    "alert_mask": lt.alert.category_t.dht_notification | lt.alert.category_t.status_notification,
    "dht_bootstrap_nodes": "dht.libtorrent.org:25401,router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881",
})

t0 = time.time()
while time.time() - t0 < ESPERA_ARRANQUE:
    nodos = ses.status().dht_nodes
    if nodos >= 100:
        break
    time.sleep(2)
print(f"Nodos DHT tras {int(time.time() - t0)} s: {ses.status().dht_nodes}")

objetivos = control + ids
peers = {h: set() for _, h in objetivos}
for _, h in objetivos:
    ses.dht_get_peers(lt.sha1_hash(bytes.fromhex(h)))

t0 = time.time()
while time.time() - t0 < ESPERA_RESPUESTAS:
    ses.wait_for_alert(1000)
    for a in ses.pop_alerts():
        if isinstance(a, lt.dht_get_peers_reply_alert):
            h = str(a.info_hash)
            if h in peers:
                peers[h].update(str(p) for p in a.peers())
    # repetir consultas cada 30 s
    if int(time.time() - t0) % 30 == 0:
        for _, h in objetivos:
            ses.dht_get_peers(lt.sha1_hash(bytes.fromhex(h)))

print()
print(f"{'peers':>5}  id        canal")
for titulo, h in objetivos:
    print(f"{len(peers[h]):>5}  {h[:8]}  {titulo}")
