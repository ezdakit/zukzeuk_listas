# Fuente alternativa: marcador de ESPN (sin clave). Mira CORS y contenido.
for l in uefa.champions esp.1 all; do
  curl -sS -H "Origin: https://ezdakit.github.io" -D out/espn_$l.headers "https://site.api.espn.com/apis/site/v2/sports/soccer/$l/scoreboard?dates=20261209" -o out/espn_$l.json
done
curl -sS -H "Origin: https://ezdakit.github.io" -D out/espn_nba.headers "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/scoreboard" -o out/espn_nba.json
