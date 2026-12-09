# Tercera pasada: página de resultados y cabeceras CORS
UA="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
curl -sSL -A "$UA" -H "Origin: https://ezdakit.github.io" -D out/resultados.headers https://www.futbolenlatv.es/resultados -o out/resultados.html
curl -sSL -A "$UA" -H "Origin: https://ezdakit.github.io" -D out/home_cors.headers https://www.futbolenlatv.es/ -o /dev/null
node sondeo/captura.js https://www.futbolenlatv.es/resultados res_
