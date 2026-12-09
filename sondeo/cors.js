const { chromium } = require('playwright');
(async () => {
  const b = await chromium.launch();
  const p = await b.newPage();
  p.on('response', async r => { if (r.url().includes('espn')) console.log('RESP', r.status(), JSON.stringify(await r.allHeaders())); });
  p.on('request', async r => { if (r.url().includes('espn')) console.log('REQ', JSON.stringify(await r.allHeaders())); });
  p.on('requestfailed', r => { if (r.url().includes('espn')) console.log('FAIL', r.failure() && r.failure().errorText); });
  await p.goto('http://localhost:8000/README.md');
  const r = await p.evaluate(async () => { try { const r = await fetch('https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=20261209'); return r.status; } catch (e) { return 'ERR ' + e.message; } });
  console.log(r);
  // También desde un origen https como el de GitHub Pages
  await p.goto('https://ezdakit.github.io/zukzeuk_listas/app/');
  const r2 = await p.evaluate(async () => { try { const r = await fetch('https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=20261209'); const j = await r.json(); return r.status + ' ' + j.events.length; } catch (e) { return 'ERR ' + e.message; } });
  console.log('github.io:', r2);
  await b.close();
})();
