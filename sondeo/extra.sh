UA="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
for d in 2026-12-08 2026-12-09; do curl -sSL -A "$UA" -X POST --data-urlencode "date=$d" https://www.futbolenlatv.es/resultados -o out/resultados_$d.html; done
curl -sSL -A "$UA" -H "Accept-Language: es-ES,es;q=0.9" https://www.futbolenlatv.es/resultados -o out/resultados_es.html
