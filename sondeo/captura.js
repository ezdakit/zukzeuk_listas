// Abre futbolenlatv.es/deporte en un navegador y apunta todas las peticiones
const { chromium } = require('playwright');
const fs = require('fs');
(async () => {
  const b = await chromium.launch();
  const p = await b.newPage({ userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36', locale: 'es-ES', timezoneId: 'Europe/Madrid' });
  const reqs = [];
  p.on('request', r => reqs.push({ t: Date.now(), type: r.resourceType(), method: r.method(), url: r.url() }));
  p.on('response', async r => {
    const ty = r.request().resourceType();
    if (['xhr', 'fetch', 'eventsource', 'other'].includes(ty)) {
      let body = ''; try { body = (await r.text()).slice(0, 4000); } catch (e) {}
      fs.appendFileSync('out/respuestas.txt', `\n===== ${r.status()} ${r.url()}\n${JSON.stringify(r.headers())}\n${body}\n`);
    }
  });
  p.on('websocket', ws => {
    fs.appendFileSync('out/ws.txt', `WS ${ws.url()}\n`);
    ws.on('framereceived', f => fs.appendFileSync('out/ws.txt', `< ${String(f.payload).slice(0, 1500)}\n`));
    ws.on('framesent', f => fs.appendFileSync('out/ws.txt', `> ${String(f.payload).slice(0, 500)}\n`));
  });
  await p.goto('https://www.futbolenlatv.es/deporte', { waitUntil: 'networkidle', timeout: 90000 }).catch(e => console.log('goto', e.message));
  await p.waitForTimeout(90000); // espera a que refresque el directo
  fs.writeFileSync('out/peticiones.json', JSON.stringify(reqs, null, 1));
  fs.writeFileSync('out/dom.html', await p.content());
  await p.screenshot({ path: 'out/pantalla.png', fullPage: false });
  await b.close();
})();
