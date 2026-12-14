# zukzeuk_listas

Listas M3U de Acestream con canales deportivos y la agenda de eventos de los próximos días.
Se regeneran solas con GitHub Actions y se publican en la raíz del repositorio.

## Ficheros generados

| Fichero | Contenido |
|---|---|
| `ezdakit.m3u` | Todos los canales de Elcano |
| `ezdakit_eventos.m3u` | Eventos de la agenda con sus streams, agrupados por fecha y competición |
| `elcano.json` | Copia de `hashes.json` de Elcano (combinada con la anterior si llega incompleta) |
| `hashes.json` | `hashes.json` de Elcano exactamente como se descargó en la última ejecución (sin combinar) |
| `eventos.json` | Agenda parseada de futbolenlatv.es, con los canales que tienen equivalencia |
| `equivalencias_canales.json` | Copia del JSON de equivalencias de canales (se usa si las fuentes remotas fallan) |
| `scraper.log` | Resumen de cada ejecución, la más reciente arriba (últimos 7 días) |

Los enlaces apuntan a `http://127.0.0.1:6878/ace/getstream?id=<hash>`, así que hace falta
el motor de Acestream funcionando en el mismo equipo que el reproductor.

## App para el móvil

En `app/` hay una web instalable (PWA) para navegar las listas, publicada con GitHub Pages en
https://ezdakit.github.io/zukzeuk_listas/app/

- Dos pestañas fijas abajo: Canales y Eventos.
- **Eventos**: primero la lista de competiciones; al entrar en una, sus eventos por fecha y hora. Al pulsar un evento salen sus opciones, p. ej. `DAZN 1 (opción 1) FHD`.
- **Canales**: primero los grupos de `ezdakit.m3u`; al entrar en uno, sus canales. Al pulsar un canal salen sus opciones igual.
- El buscador busca en todo, sin tener que entrar antes en una competición o grupo.
- Cada opción abre el enlace `acestream://<id>` en la app de Acestream.
- Lee `ezdakit_eventos.m3u` y `ezdakit.m3u` de la propia web (si fallan, de raw.githubusercontent.com).

## Cómo funciona

Todo está en `scrape_eventos.py`, que lanza el workflow `.github/workflows/scrape.yml`
(cron cada 4 horas y ejecución manual). El script hace cuatro fases:

1. **Elcano**: descarga `hashes.json` por IPNS. Prueba las dos claves a la vez; en cada una, primero
   el nodo IPFS que el workflow arranca en el runner, luego el worker directo y por último pasarelas
   públicas. Si responden las dos, se queda con el fichero más reciente (campo `generated`).
   Si todo falla, usa la copia anterior de `elcano.json`.
2. **Equivalencias**: descarga `equivalencias_canales.json` de las URLs configuradas, en orden;
   si fallan todas, usa la copia del repositorio.
3. **Agenda**: extrae los eventos de https://www.futbolenlatv.es/deporte.
4. **Cruce**: quita los eventos que empezaron hace más de 3 horas y, para cada evento, busca sus canales en las equivalencias y los streams de Elcano
   que corresponden, y escribe `eventos.json` y `ezdakit_eventos.m3u`.

Al final el workflow sube los ficheros que han cambiado. Si una fase falla, no se sobrescriben
sus ficheros y la ejecución termina en error.

Nota: GitHub puede retrasar o saltarse ejecuciones programadas, así que además se lanza
el workflow a mano (`workflow_dispatch`) todos los días a las 11:34 y las 16:34 (hora de Madrid)
desde una tarea programada externa.

## Fuentes externas

Todas las URLs, claves IPNS, pasarelas y demás recursos externos que usan el script y el workflow
están en [FUENTES.md](FUENTES.md).

## Configuración

Se ajusta con variables de entorno (todas opcionales); la lista completa está en la cabecera
de `scrape_eventos.py`. Las más útiles:

- `LOG_LEVEL`: `INFO` (por defecto), `DEBUG`, `WARN` o `ERROR`. También se elige al lanzar el workflow a mano.
- `ELCANO_IPNS_KEYS`, `ELCANO_DIRECT_BASES`, `ELCANO_FALLBACK_URLS`, `IPFS_GATEWAYS`: orígenes de `hashes.json`.
- `EQUIVALENCIAS_URLS`: orígenes del JSON de equivalencias.
- `ELCANO_MAX_SECONDS`: tiempo máximo para conseguir `hashes.json` (300 s por defecto).
- `EVENTOS_MARGEN_HORAS`: horas desde el inicio de un evento en que sigue en las listas (3 por defecto).

## Ejecutar en local

```bash
pip install requests beautifulsoup4
python scrape_eventos.py
```

Sin un nodo IPFS local, el script tira directamente del worker y las pasarelas.

<!-- kYgyp7 -->
