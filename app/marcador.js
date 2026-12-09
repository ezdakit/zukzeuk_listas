"use strict";
// Marcadores en directo desde el marcador público de ESPN (sin clave; la web permite
// leerlo desde otras páginas). No es una API oficial: si deja de responder, la app
// sigue como siempre, con las etiquetas calculadas por la hora.
//
// Cada partido de nuestra lista se empareja con uno de ESPN por la hora de inicio
// (±25 min) y los nombres de los equipos (ESPN los da en inglés: "Internazionale",
// "Bayern Munich"...).

const Marcador = (() => {
  const BASE = "https://site.api.espn.com/apis/site/v2/sports/";
  const DEPORTES = ["soccer/all", "basketball/nba"];
  const MARGEN_MS = 25 * 60 * 1000;

  // Palabras que no distinguen equipos.
  const RELLENO = new Set(["fc", "cf", "cd", "sd", "ud", "sc", "ac", "afc", "cfc", "ca", "rc", "rcd", "club", "de", "del",
    "la", "el", "los", "las", "the", "and", "y", "femenino", "femenina", "women", "w", "fem", "sad", "calcio", "1.", "ssc"]);
  // Nombres que no se parecen entre el castellano y el inglés de ESPN.
  const ALIAS = { internazionale: "inter", munich: "munchen", psg: "paris", germain: "paris",
    brujas: "brugge", bruges: "brugge", copenhagen: "copenhague", kobenhavn: "copenhague",
    zvezda: "estrella", salzburgo: "salzburg", colonia: "koln", cologne: "koln", praga: "prague",
    praha: "prague", basilea: "basel", marsella: "marseille", rome: "roma", naples: "napoli", napoles: "napoli",
    lisbon: "lisboa", turin: "torino", florencia: "fiorentina", londres: "london" };

  const sinAcentos = (s) => s.normalize("NFD").replace(/[̀-ͯ]/g, "").toLowerCase();
  function palabras(nombre) {
    return sinAcentos(nombre || "").replace(/[^a-z0-9 ]+/g, " ").split(/\s+/)
      .filter((p) => p && !RELLENO.has(p)).map((p) => ALIAS[p] || p);
  }
  // Parecido entre dos nombres de equipo: 0 si nada en común.
  function parecido(a, b) {
    const pa = palabras(a), pb = palabras(b);
    if (!pa.length || !pb.length) return 0;
    let puntos = 0;
    for (const x of pa) {
      for (const y of pb) {
        if (x === y) { puntos += 2; break; }
        if (x.length >= 4 && y.length >= 4 && (x.startsWith(y) || y.startsWith(x))) { puntos += 1; break; }
      }
    }
    return puntos / Math.max(pa.length, pb.length);
  }

  // Texto corto del estado en castellano: "67'", "Descanso", "Final"...
  function textoEstado(st) {
    const t = st.type || {};
    const n = t.name || "";
    if (/HALFTIME/.test(n)) return "Descanso";
    if (/POSTPONED/.test(n)) return "Aplazado";
    if (/CANCELED|ABANDONED/.test(n)) return "Suspendido";
    if (t.state === "post") {
      if (/PEN/.test(n)) return "Final (penaltis)";
      if (/AET|OT/.test(n) || /OT/.test(t.shortDetail || "")) return "Final (prórroga)";
      return "Final";
    }
    if (t.state !== "in") return "";
    let d = t.shortDetail || st.displayClock || "";
    // Baloncesto: "5:12 - 3rd", "End of 3rd", "Halftime"
    d = d.replace(/Halftime/i, "Descanso").replace(/^End of (\d)\w+/i, "Fin $1º C")
      .replace(/(\d)(st|nd|rd|th)\b/g, "$1º C").replace(/\bOT\b/, "Prórroga");
    return d;
  }

  function leerEventos(json) {
    const out = [];
    for (const e of json.events || []) {
      const c = (e.competitions || [])[0];
      if (!c) continue;
      const casa = c.competitors.find((x) => x.homeAway === "home") || c.competitors[0];
      const fuera = c.competitors.find((x) => x.homeAway === "away") || c.competitors[1];
      if (!casa || !fuera) continue;
      const st = c.status || e.status || {};
      const nombres = (x) => [x.team.displayName, x.team.shortDisplayName, x.team.name, x.team.location].filter(Boolean);
      out.push({
        inicio: new Date(e.date).getTime(),
        casa: nombres(casa), fuera: nombres(fuera),
        golesCasa: casa.score, golesFuera: fuera.score,
        estado: (st.type || {}).state || "pre",
        texto: textoEstado(st),
      });
    }
    return out;
  }

  const mejorParecido = (nuestro, suyos) => Math.max(0, ...suyos.map((s) => parecido(nuestro, s)));

  // Busca el partido de ESPN de un evento nuestro ({inicio: Date, partido: "A vs B"}).
  function emparejar(ev, lista) {
    const [local, visitante] = ev.partido.split(/\s+vs\.?\s+/i);
    if (!visitante) return null;
    const t = ev.inicio.getTime();
    let mejor = null, mejorP = 0;
    for (const m of lista) {
      if (Math.abs(m.inicio - t) > MARGEN_MS) continue;
      const directo = [mejorParecido(local, m.casa), mejorParecido(visitante, m.fuera)];
      const cruzado = [mejorParecido(local, m.fuera), mejorParecido(visitante, m.casa)];
      for (const [pl, pv, girado] of [[...directo, false], [...cruzado, true]]) {
        // Los dos equipos tienen que parecerse algo, o uno mucho si a la misma hora.
        const ok = (pl > 0 && pv > 0) || (Math.max(pl, pv) >= 1 && Math.abs(m.inicio - t) <= 5 * 60 * 1000);
        if (ok && pl + pv > mejorP) { mejorP = pl + pv; mejor = { m, girado }; }
      }
    }
    if (!mejor) return null;
    const { m, girado } = mejor;
    const goles = m.golesCasa == null ? "" : girado ? `${m.golesFuera}-${m.golesCasa}` : `${m.golesCasa}-${m.golesFuera}`;
    return { estado: m.estado, texto: m.texto, goles: m.estado === "pre" ? "" : goles };
  }

  // ESPN agrupa los partidos por día de la hora de Nueva York y no admite rangos de fechas.
  const diaNY = new Intl.DateTimeFormat("en-CA", { timeZone: "America/New_York", year: "numeric", month: "2-digit", day: "2-digit" });
  const aaaammdd = (t) => diaNY.format(new Date(t)).replace(/-/g, "");

  // Descarga los marcadores de los días que cubren los eventos dados.
  async function descargar(eventos) {
    const dias = [...new Set(eventos.map((e) => aaaammdd(e.inicio.getTime())))];
    const urls = DEPORTES.flatMap((d) => dias.map((f) => `${BASE}${d}/scoreboard?dates=${f}&limit=300`));
    const res = await Promise.allSettled(urls.map((u) =>
      fetch(u, { cache: "no-store" }).then((r) => { if (!r.ok) throw new Error(r.status); return r.json(); })));
    if (res.every((r) => r.status === "rejected")) throw res[0].reason;
    return res.filter((r) => r.status === "fulfilled").flatMap((r) => leerEventos(r.value));
  }

  return { descargar, emparejar, parecido, leerEventos, textoEstado };
})();

if (typeof module !== "undefined") module.exports = Marcador;
