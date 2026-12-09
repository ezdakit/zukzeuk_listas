python3 -m http.server 8000 >/dev/null 2>&1 &
sleep 2
node sondeo/app_prueba.js > out/app_prueba.txt 2>&1
