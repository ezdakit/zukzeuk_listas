python3 -m http.server 8000 >/dev/null 2>&1 &
sleep 2
node sondeo/cors.js > out/cors.txt 2>&1
for enc in "gzip" "gzip, deflate, br, zstd"; do
curl -sS -o /dev/null -D - -H "Origin: http://localhost:8000" -H "Accept-Encoding: $enc" -H "Sec-Fetch-Mode: cors" -H "Sec-Fetch-Site: cross-site" -H "Referer: http://localhost:8000/" -A "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) HeadlessChrome/131.0.0.0 Safari/537.36" "https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=20261209" | grep -iE "^HTTP|access-control-allow-origin|content-encoding" >> out/cors.txt; echo "-- $enc" >> out/cors.txt
done
