// Abre la app servida en local, con las respuestas de ESPN sustituidas por una copia
// guardada del 9/12/2026, y la hora del navegador fijada a las 22:50 de ese día.
const { chromium } = require('playwright');
const fs = require('fs');
// Dos partidos se ponen "en juego" para ver cómo se pintan: minuto 67 y descanso.
const datos = JSON.parse(fs.readFileSync('sondeo/espn_9dic.json', 'utf8'));
for (const e of datos.events) {
  const st = e.competitions[0].status;
  if (/Arsenal/.test(e.name)) st.type = { name: 'STATUS_SECOND_HALF', state: 'in', shortDetail: "67'" };
  if (/Liverpool/.test(e.name)) st.type = { name: 'STATUS_HALFTIME', state: 'in', shortDetail: 'HT' };
}
const futbol = JSON.stringify(datos);
(async () => {
  const b = await chromium.launch();
  for (const [modo, vp] of [['0', { width: 420, height: 900 }], ['1', { width: 1280, height: 720 }]]) {
    const ctx = await b.newContext({ locale: 'es-ES', timezoneId: 'Europe/Madrid', viewport: vp, deviceScaleFactor: 1, serviceWorkers: 'block' });
    await ctx.route('https://site.api.espn.com/**', (r) => r.fulfill({ status: 200, contentType: 'application/json',
      headers: { 'access-control-allow-origin': '*' }, body: r.request().url().includes('soccer') ? futbol : '{"events":[]}' }));
    const p = await ctx.newPage();
    await p.clock.install({ time: new Date('2026-12-09T21:50:00Z') });
    const pedidas = [];
    p.on('request', (r) => { if (r.url().includes('espn')) pedidas.push(r.url()); });
    p.on('pageerror', (e) => console.log('ERROR', e.message));
    await p.goto('http://localhost:8000/app/?tv=' + modo, { waitUntil: 'networkidle' });
    await p.clock.runFor(3000);
    await p.waitForTimeout(2000);
    console.log('== modo tv=' + modo, '\nPeticiones:', pedidas.join(' '));
    const filas = await p.$$eval('.fila', (fs) => fs.map((f) => f.innerText.replace(/\s+/g, ' ')).filter((t) => /FINAL|●|DESCANSO|EN JUEGO/.test(t)));
    console.log(filas.slice(0, 30).join('\n'));
    await p.screenshot({ path: `out/app_tv${modo}.png` });
    if (modo === '0') {
      for (const comp of ['Champions League Fase Liga', 'La Liga EA Sports']) {
        await p.locator('.fila', { hasText: comp }).first().click().catch((e) => console.log('sin', comp));
        await p.waitForTimeout(500);
        console.log('-- ' + comp);
        console.log((await p.$$eval('.fila', (fs) => fs.map((f) => f.innerText.replace(/\s+/g, ' ')))).join('\n'));
        await p.screenshot({ path: `out/app_${comp.split(' ')[0]}.png` });
        await p.goBack(); await p.waitForTimeout(300);
      }
    }
    await ctx.close();
  }
  await b.close();
})();
