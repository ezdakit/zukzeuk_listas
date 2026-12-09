const { chromium } = require('playwright');
(async () => {
  for (const ua of [null, 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36']) {
    const b = await chromium.launch();
    const p = await b.newPage(ua ? { userAgent: ua } : {});
    await p.goto('http://localhost:8000/README.md');
    const u = 'https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=20261209';
    for (const opt of [{}, { cache: 'no-store' }, { cache: 'no-cache' }]) {
      const r = await p.evaluate(async ([u, o]) => { try { const r = await fetch(u, o); const j = await r.json(); return r.status + ' ' + (j.events || []).length; } catch (e) { return 'ERR ' + e.message; } }, [u + (opt.cache ? '&x=' + opt.cache : ''), opt]);
      console.log(ua ? 'UA normal' : 'UA headless', JSON.stringify(opt), r);
    }
    await b.close();
  }
})();
