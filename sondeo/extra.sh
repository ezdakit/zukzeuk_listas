# Segunda pasada: portada de fútbol (tiene el carrusel resultadosDirecto)
UA="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
curl -sSL -A "$UA" https://www.futbolenlatv.es/ -o out/home.html
node sondeo/captura.js https://www.futbolenlatv.es/ home_
