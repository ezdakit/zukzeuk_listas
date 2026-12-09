python3 -m http.server 8000 >/dev/null 2>&1 &
sleep 2
node sondeo/cors.js > out/cors.txt 2>&1
