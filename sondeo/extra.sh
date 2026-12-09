for q in "soccer/all/scoreboard?dates=20261209&limit=300" "basketball/nba/scoreboard?dates=20261209&limit=300"; do
  curl -sS --compressed -H "Origin: http://localhost:8000" -D - "https://site.api.espn.com/apis/site/v2/sports/$q" -o out/q.json | grep -iE "^HTTP|access-control" >> out/rango.txt
  python3 -c "import json;d=json.load(open('out/q.json'));print('$q', len(d.get('events',[])))" >> out/rango.txt
done
python3 -m http.server 8000 >/dev/null 2>&1 &
sleep 2
node sondeo/app_prueba.js > out/app_prueba.txt 2>&1
