U="https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=20261209"
HL="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) HeadlessChrome/131.0.0.0 Safari/537.36"
CH="Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
t() { echo "$1: $(curl -sS -o /dev/null -w '%{http_code}' "${@:2}" "$U")" >> out/cors.txt; }
t "nada"
t "UA headless" -A "$HL"
t "UA chrome" -A "$CH"
t "UA chrome + origin github" -A "$CH" -H "Origin: https://ezdakit.github.io" -H "Referer: https://ezdakit.github.io/"
t "UA chrome + sec-fetch" -A "$CH" -H "Origin: https://ezdakit.github.io" -H "Sec-Fetch-Mode: cors" -H "Sec-Fetch-Site: cross-site" -H "Sec-Fetch-Dest: empty"
t "UA chrome + sec-ch-ua" -A "$CH" -H 'sec-ch-ua: "Chromium";v="131", "Not_A Brand";v="24"' -H "sec-ch-ua-mobile: ?1"
t "UA headless + sec-ch-ua headless" -A "$HL" -H 'sec-ch-ua: "HeadlessChrome";v="131"'
t "curl UA + origin localhost" -H "Origin: http://localhost:8000"
t "curl UA + referer" -H "Referer: https://ezdakit.github.io/"
