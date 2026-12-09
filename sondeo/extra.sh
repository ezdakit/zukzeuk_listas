curl -sS "https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=20261208-20261210&limit=500" -o out/rango.json
python3 -c "import json;d=json.load(open('out/rango.json'));print('rango', len(d.get('events',[])))" > out/rango.txt
python3 -m http.server 8000 >/dev/null 2>&1 &
sleep 2
node sondeo/app_prueba.js > out/app_prueba.txt 2>&1
