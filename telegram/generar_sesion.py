"""Crea la sesión de Telegram para el lector del canal (se ejecuta una sola vez en tu ordenador).

Uso:
    pip install telethon
    python generar_sesion.py

Pide el api_id y el api_hash (de https://my.telegram.org > API development tools),
el teléfono de la cuenta y el código que Telegram manda a la app. Al final imprime
una cadena larga: guárdala como secreto TG_SESSION en GitHub (Settings > Secrets and
variables > Actions), junto a TG_API_ID y TG_API_HASH. No la compartas con nadie:
quien la tenga puede entrar en la cuenta. Para anularla: Telegram > Ajustes >
Dispositivos > cerrar la sesión "zukzeuk-lector".
"""
from telethon.sync import TelegramClient
from telethon.sessions import StringSession

api_id = int(input("api_id: ").strip())
api_hash = input("api_hash: ").strip()

with TelegramClient(StringSession(), api_id, api_hash, device_model="zukzeuk-lector") as client:
    yo = client.get_me()
    print(f"\nSesión creada para {yo.first_name} (@{yo.username or '-'}).")
    print("\nCopia esta línea entera en el secreto TG_SESSION:\n")
    print(client.session.save())
