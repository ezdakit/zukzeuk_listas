"""Lee el tema "Eventos Acestream" del grupo privado de Telegram y saca los ids de Acestream.

Cada mensaje trae líneas "Canal calidad estrellas" (p. ej. "M+ LaLiga 720p *") seguidas
del id de 40 caracteres. Se guarda en telegram.json con el mismo formato que elcano.json
({"generated", "count", "hashes": [{"title", "hash", ...}]}).

Variables de entorno:
    TG_API_ID, TG_API_HASH, TG_SESSION   credenciales (secretos de Actions)
    TG_CHAT        id del grupo (t.me/c/2228968918/... -> -1002228968918)
    TG_TOPIC       id del tema dentro del grupo (61); vacío = todo el grupo
    TG_HORAS       solo mensajes de las últimas N horas (por defecto 48)
    TG_TANDA       horas de una tanda (por defecto 6): se busca la publicación grande más
                   reciente (TG_MIN_IDS ids o más en TG_TANDA horas) y se toma esa tanda más
                   los mensajes sueltos posteriores, para no mezclar la de hoy con la de ayer
                   y que un mensaje suelto (p. ej. solo Teledeporte) no la tape
    TG_MIN_IDS     ids mínimos para considerar una tanda como publicación completa (20)
    TG_SALIDA      fichero de salida (telegram.json)
"""
import json
import os
import re
import sys
from datetime import datetime, timedelta, timezone

from telethon.sync import TelegramClient
from telethon.sessions import StringSession

HEX_RE = re.compile(r"(?:acestream://)?\b([0-9a-fA-F]{40})\b")
CALIDAD_RE = re.compile(r"\b(\d{3,4}p|4k|uhd|fhd|hd|sd)\b", re.I)


def extraer(texto):
    """Devuelve [(título, hash)] a partir del texto de un mensaje."""
    salida, ultimo_titulo = [], None
    # Un id puede venir partido en dos líneas: se juntan las líneas que son solo hex.
    lineas = [l.strip() for l in (texto or "").splitlines()]
    unidas, buf = [], ""
    for l in lineas:
        limpio = re.sub(r"^acestream://", "", l)
        if re.fullmatch(r"[0-9a-fA-F]+", limpio or "-") and len(buf + limpio) <= 40:
            buf += limpio
            if len(buf) == 40:
                unidas.append(buf)
                buf = ""
            continue
        if buf:
            unidas.append(buf)
            buf = ""
        unidas.append(l)
    if buf:
        unidas.append(buf)
    for l in unidas:
        if not l:
            continue
        m = HEX_RE.search(l)
        if m:
            resto = HEX_RE.sub("", l).strip(" :-|")
            titulo = resto or ultimo_titulo or "Sin nombre"
            salida.append((titulo, m.group(1).lower()))
        else:
            ultimo_titulo = l
    return salida


def main():
    faltan = [v for v in ("TG_API_ID", "TG_API_HASH", "TG_SESSION") if not os.getenv(v)]
    if faltan:
        print(f"Faltan los secretos {', '.join(faltan)}; no se lee Telegram.")
        return 0
    chat = int(os.getenv("TG_CHAT", "-1002228968918"))
    tema = os.getenv("TG_TOPIC", "61").strip()
    horas = float(os.getenv("TG_HORAS", "48"))
    tanda = float(os.getenv("TG_TANDA", "6"))
    salida = os.getenv("TG_SALIDA", "telegram.json")
    desde = datetime.now(timezone.utc) - timedelta(hours=horas)

    minimo = int(os.getenv("TG_MIN_IDS", "20"))
    candidatos = []  # (msg, [(título, hash)]) del más reciente al más antiguo
    with TelegramClient(StringSession(os.environ["TG_SESSION"]), int(os.environ["TG_API_ID"]),
                        os.environ["TG_API_HASH"], device_model="zukzeuk-lector") as client:
        grupo = client.get_entity(chat)
        print(f"Grupo: {getattr(grupo, 'title', chat)}")
        kwargs = {"reply_to": int(tema)} if tema else {}
        for msg in client.iter_messages(grupo, limit=200, **kwargs):
            if msg.date < desde:
                break
            ids = extraer(msg.message)
            if ids:
                candidatos.append((msg, ids))

    # Corte: la publicación grande más reciente. Para cada mensaje se cuentan los ids de
    # los mensajes de las TG_TANDA horas anteriores; el primero (más reciente) que llegue a
    # TG_MIN_IDS marca la tanda. Si ninguno llega, se usa el mensaje más reciente.
    corte = None
    for i, (msg, _) in enumerate(candidatos):
        total = sum(len(ids) for m, ids in candidatos[i:] if m.date >= msg.date - timedelta(hours=tanda))
        if total >= minimo:
            corte = msg.date - timedelta(hours=tanda)
            break
    if corte is None and candidatos:
        corte = candidatos[0][0].date - timedelta(hours=tanda)

    entradas, vistos, mensajes = [], set(), 0
    for msg, ids in candidatos:
        if msg.date < corte:
            break
        mensajes += 1
        for titulo, h in ids:
            if h in vistos:
                continue
            vistos.add(h)
            cal = CALIDAD_RE.search(titulo)
            entradas.append({
                "title": titulo,
                "hash": h,
                "calidad": cal.group(1) if cal else "",
                "mensaje": msg.id,
                "fecha": msg.date.isoformat(),
                "primera_linea": (msg.message or "").strip().splitlines()[0] if msg.message else "",
            })
    if not entradas:
        print(f"Ningún id en las últimas {horas:g} h; no se toca {salida}.")
        return 0
    datos = {
        "generated": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "fuente": "telegram",
        "mensajes": mensajes,
        "count": len(entradas),
        "hashes": entradas,
    }
    with open(salida, "w", encoding="utf-8") as f:
        json.dump(datos, f, ensure_ascii=False, indent=2)
    print(f"{mensajes} mensajes con ids (tanda de {tanda:g} h dentro de las últimas {horas:g} h), {len(entradas)} ids -> {salida}")
    for e in entradas[:15]:
        print(f"  {e['title']:<40} {e['hash']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
