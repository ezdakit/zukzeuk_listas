# Fuentes externas

Referencia rápida de todo lo que `scrape_eventos.py` y `.github/workflows/scrape.yml` consultan
o usan fuera del repositorio. Casi todo se puede cambiar con la variable de entorno indicada,
sin tocar el código (los valores por defecto están en la cabecera de `scrape_eventos.py`).

Revisado el 2026-12-09.

## 1. Elcano: lista de canales (`hashes.json`)

Es la fuente principal: la lista de canales con su id de Acestream (`hash`), grupo, logo y `tvg_id`.
Se guarda como `elcano.json` y de ella salen `ezdakit.m3u` y los streams de `ezdakit_eventos.m3u`.
Se usa en la fase 1 del script (`fetch_elcano`, con `_from_ipfs_cli` y `_from_http`).

### Claves IPNS

| Orden | Clave | Uso |
|---|---|---|
| 1ª (preferente) | `k51qzi5uqu5dh5qej4b9wlcr5i6vhc7rcfkekhrxqek5c9lk6gdaiik820fecs` | Clave principal de Elcano |
| 2ª (reserva) | `k51qzi5uqu5di462t7j4vu4akwfhvtjhy88qbupktvoacqfqe9uforjvhyi4wr` | Clave de reserva |

- Variable: `ELCANO_IPNS_KEYS` (separadas por comas, en orden de preferencia).
- Fichero dentro de la clave: `hashes.json` (variable `ELCANO_FILE_PATH`).
- Ruta completa: `/ipns/<clave>/hashes.json`.
- Se prueban las dos claves a la vez y se queda con el `hashes.json` cuyo campo `generated` sea más reciente.

Para abrirlo a mano en el navegador:

- https://tokyo.elcano-ipfs.workers.dev/k51qzi5uqu5dh5qej4b9wlcr5i6vhc7rcfkekhrxqek5c9lk6gdaiik820fecs/hashes.json
- https://tokyo.elcano-ipfs.workers.dev/k51qzi5uqu5di462t7j4vu4akwfhvtjhy88qbupktvoacqfqe9uforjvhyi4wr/hashes.json
- https://dweb.link/ipns/k51qzi5uqu5dh5qej4b9wlcr5i6vhc7rcfkekhrxqek5c9lk6gdaiik820fecs/hashes.json
- https://dweb.link/ipns/k51qzi5uqu5di462t7j4vu4akwfhvtjhy88qbupktvoacqfqe9uforjvhyi4wr/hashes.json

### Orden en que se intenta, para cada clave

| Paso | Origen | Cómo se pide | Variable |
|---|---|---|---|
| 1 | Nodo IPFS (Kubo) que arranca el workflow en el runner | `ipfs resolve /ipns/<clave>` y `ipfs cat /ipfs/<cid>/hashes.json` | (binario `ipfs` en el PATH) |
| 2 | Worker de Elcano (Cloudflare) | `https://tokyo.elcano-ipfs.workers.dev/<clave>/hashes.json` | `ELCANO_DIRECT_BASES` |
| 3 | URLs directas extra (solo con la 1ª clave; vacías por defecto) | la URL tal cual | `ELCANO_FALLBACK_URLS` / `ELCANO_FALLBACK_URL` |
| 4 | Pasarelas IPFS públicas, en este orden | `<pasarela>/ipns/<clave>/hashes.json` | `IPFS_GATEWAYS` |

Pasarelas públicas por defecto:

| Pasarela | URL |
|---|---|
| Protocol Labs | https://dweb.link |
| ipfs.io | https://ipfs.io |
| Storacha (web3.storage) | https://w3s.link |
| Pinata | https://gateway.pinata.cloud |

Si todo falla, se usa la copia anterior `elcano.json` del repositorio. Si el `hashes.json` nuevo trae
menos de la mitad de entradas que la copia (`ELCANO_MIN_FRACCION`), se conserva la copia y se le
añaden las entradas nuevas.

Los campos `logo` de `hashes.json` apuntan a imágenes en varios sitios (raw.githubusercontent.com,
i.ibb.co, adslzone.net, etc.); el script no los copia a las listas M3U.

## 2. Equivalencias de canales (`equivalencias_canales.json`)

Relaciona el nombre de cada canal en la agenda de futbolenlatv con los `tvg_id` de Elcano.
Se usa en la fase 2 (`fetch_equivalencias`) y en el cruce de la fase 4 (`cruzar_eventos`).

| Orden | URL | Uso |
|---|---|---|
| 1 | https://kiroideuno.pages.gay/equivalencias_canales.json | Fuente principal |
| 2 | https://andrenalina.wasmer.app/equivalencias_canales.json | Reserva |
| 3 | `equivalencias_canales.json` del repositorio | Copia local si fallan las dos |

- Variable: `EQUIVALENCIAS_URLS` (separadas por comas, en orden). Timeout: `EQUIVALENCIAS_TIMEOUT` (15 s).

## 3. Agenda de eventos (futbolenlatv.es)

| URL | Uso | Variable |
|---|---|---|
| https://www.futbolenlatv.es/deporte | Agenda de eventos deportivos de los próximos días, con hora, competición y canales. Se parsea el HTML (`scrape_futbolenlatv` / `parse_agenda`) y sale `eventos.json` | `FUTBOL_URL` |

Las peticiones HTTP del script llevan un User-Agent de Chrome en Windows (`HTTP_HEADERS`).
Si cambia el HTML de la página, la fase 3 extrae 0 eventos y lo avisa en el log.

## 3b. Marcadores en directo (app, ESPN)

Los pide la app desde el navegador (`app/marcador.js`), no el script. Es el marcador público de ESPN,
sin clave y sin API oficial: si deja de responder, la app sigue con las etiquetas calculadas por la hora.

| URL | Uso |
|---|---|
| https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=AAAAMMDD | Fútbol de todas las competiciones que cubre ESPN: marcador, minuto, descanso, final |
| https://site.api.espn.com/apis/site/v2/sports/basketball/nba/scoreboard?dates=AAAAMMDD | NBA |

El día va en hora de Nueva York y no admite rangos. Cada partido se empareja con los de la lista por
hora de inicio (±25 min) y nombres de equipo (`ALIAS` para los que cambian entre castellano e inglés).
ESPN responde 403 a navegadores "HeadlessChrome" (pruebas automáticas); a un navegador normal, no.

## 4. Guías de programación (EPG) en las listas M3U

No las descarga el script: se escriben en la cabecera `#EXTM3U url-tvg="..."` de las listas para que
el reproductor las cargue (`M3U_HEADER`).

| URL | Uso |
|---|---|
| https://raw.githubusercontent.com/davidmuma/EPG_dobleM/master/guiatv.xml | EPG de canales españoles (dobleM) |
| https://epgshare01.online/epgshare01/epg_ripper_NL1.xml.gz | EPG complementaria (epgshare01) |

## 5. Motor de Acestream (en el equipo del usuario)

| URL | Uso |
|---|---|
| `http://127.0.0.1:6878/ace/getstream?id=<hash>` | Enlace de cada canal y evento en las listas M3U. Necesita el motor de Acestream en el mismo equipo que el reproductor (`EVENTS_URL_TEMPLATE`, `CHANNELS_URL_TEMPLATE`) |

## 6. Workflow `.github/workflows/scrape.yml`

| Recurso | Uso |
|---|---|
| `actions/checkout@v6` | Descarga el repositorio en el runner |
| `actions/setup-python@v6` (Python 3.12) | Instala Python |
| PyPI: `requests`, `beautifulsoup4` (sin versión fijada) | Dependencias del script |
| Releases de GitHub `ipfs/kubo`, versión `v0.43.2` (`KUBO_VERSION`) | Binario del nodo IPFS: `kubo_v0.43.2_linux-amd64.tar.gz` y su `.sha512`, que se comprueba antes de instalar. Página: https://github.com/ipfs/kubo/releases |
| Red IPFS pública (DHT, modo `dhtclient`) | El nodo Kubo se conecta a peers para resolver las claves IPNS |
| `actions/upload-artifact@v6` | Sube la carpeta `debug/` solo si la ejecución falla (7 días) |
| Ubuntu 24.04 (`runs-on: ubuntu-24.04`) | Runner de GitHub Actions |

Programación: cron `22 */4 * * *` (cada 4 horas, minuto 22, UTC) y ejecución manual (`workflow_dispatch`).
Además, una tarea programada externa lo lanza a mano a las 11:34 y 16:34 (hora de Madrid).

## 7. Salidas publicadas

El workflow sube las salidas a la raíz de la rama `main`, así que se pueden usar directamente:

| Fichero | URL |
|---|---|
| `ezdakit.m3u` | https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit.m3u |
| `ezdakit_eventos.m3u` | https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit_eventos.m3u |
| `eventos.json` | https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/eventos.json |
| `elcano.json` | https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/elcano.json |
| `scraper.log` | https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/scraper.log |

## Telegram: canal "Eventos Acestream"

Segunda fuente de ids. El paso "Leer ids del canal de Telegram" de `scrape.yml` ejecuta
`telegram/leer_canal.py`, que entra con una cuenta miembro del grupo y guarda en `telegram.json`
los pares "Canal calidad estrellas" + id de la última tanda publicada (por defecto, los mensajes
hasta 6 h más antiguos que el más reciente, dentro de las últimas 48 h).

- Secretos de Actions: `TG_API_ID`, `TG_API_HASH`, `TG_SESSION` (la sesión se crea una vez con
  `telegram/generar_sesion.py`). Si faltan o la sesión deja de valer, el paso falla sin parar el resto.
- Variables: `TG_CHAT`, `TG_TOPIC`, `TG_HORAS`, `TG_TANDA` (en `leer_canal.py`); en el script,
  `TELEGRAM_FILE` y `TELEGRAM_MAX_HORAS` (30 h: un `telegram.json` más viejo no se usa).
- Los ids se añaden a los de Elcano sin repetir hashes y salen en `ezdakit.m3u` con la marca `(T-xxx)`
  (los de Elcano llevan `(E-xxx)`) y en `ezdakit_eventos.m3u` igual que los demás. Grupo, logo y
  `tvg-id` se copian de la entrada de Elcano con el mismo nombre de canal.

## Icastresana: lista pública `Icastresana/lista1`

Tercera fuente de ids. El script descarga el M3U `peticiones` del repositorio público
[Icastresana/lista1](https://github.com/Icastresana/lista1) (si falla, `Probando`, que trae los
mismos ids con enlaces `acestream://`). Su `eventos.m3u` no se lee: sus ids están casi todos en
`peticiones` y no dice el canal.

- URLs: `ICASTRESANA_URLS` (separadas por comas, en orden).
  - https://raw.githubusercontent.com/Icastresana/lista1/main/peticiones
  - https://raw.githubusercontent.com/Icastresana/lista1/main/Probando
- Se omiten las entradas marcadas `(disabled)`. Nombre del canal: el `tvg-id` sin "HD" en los canales
  españoles ("M+ LaLiga"); en los extranjeros, el nombre visible con el país ("DAZN 1 · Portugal"),
  para que no se mezclen con el canal español del mismo nombre.
- Los ids se añaden tras los de Elcano y Telegram sin repetir hashes, con la marca `(I-xxx)` en
  `ezdakit.m3u` y `ezdakit_eventos.m3u`. En la app salen como opciones I1, I2…
- Se guarda una copia en `icastresana.json`; si la descarga falla se usa mientras tenga menos de
  `ICASTRESANA_MAX_HORAS` (30 h).
