// Abre la app servida en local y lista las etiquetas de marcador que pinta.
const { chromium } = require('playwright');
(async () => {
  const b = await chromium.launch();
  const p = await b.newPage({ locale: 'es-ES', timezoneId: 'Europe/Madrid', viewport: { width: 420, height: 900 }, deviceScaleFactor: 1 });
  const espn = [];
  p.on('response', r => { if (r.url().includes('espn.com')) espn.push(r.status() + ' ' + r.url()); });
  p.on('console', m => console.log('consola:', m.text()));
  await p.goto('http://localhost:8000/app/?tv=0', { waitUntil: 'networkidle' });
  await p.waitForTimeout(8000);
  console.log('ESPN:', espn.join('\n'));
  const etq = await p.$$eval('.fila', fs => fs.map(f => f.innerText.replace(/\s+/g, ' ')).filter(t => /FINAL|●|DESCANSO|EN JUEGO|TERMINADO/.test(t)));
  console.log(etq.slice(0, 40).join('\n'));
  await p.screenshot({ path: 'out/app.png' });
  await p.goto('http://localhost:8000/app/?tv=1', { waitUntil: 'networkidle' });
  await p.setViewportSize({ width: 1280, height: 720 });
  await p.waitForTimeout(8000);
  await p.screenshot({ path: 'out/app_tv.png' });
  await b.close();
})();
