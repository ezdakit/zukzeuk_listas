"use strict";

// Las listas están en la raíz del repositorio. Primero se piden a GitHub Pages
// (misma web) y, si falla, a raw.githubusercontent.com.
const FUENTES = {
  eventos: ["../ezdakit_eventos.m3u", "https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit_eventos.m3u"],
  canales: ["../ezdakit.m3u", "https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit.m3u"],
};
const RANGO_CALIDAD = { UHD: 0, FHD: 1, HD: 2, SD: 3, "": 4 };
// Etiquetas de los eventos: "empieza pronto" en los 30 min antes de la hora,
// "en juego" durante las 2 h siguientes y "terminado" después.
const PRONTO_MS = 30 * 60 * 1000;
const DURACION_MS = 2 * 3600 * 1000;

const $ = (s) => document.querySelector(s);
const estado = { tab: "eventos", comp: null, grupo: null, eventos: [], canales: [], filtro: "" };

// ---------------------------------------------------------------- utilidades
function quitarAcentos(s) {
  return s.normalize("NFD").replace(/[̀-ͯ]/g, "").toLowerCase();
}
function idAcestream(url) {
  const m = /[?&]id=([0-9a-f]{40})/i.exec(url) || /^acestream:\/\/([0-9a-f]{40})/i.exec(url);
  return m ? m[1].toLowerCase() : null;
}
function el(tag, attrs = {}, ...hijos) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === "class") e.className = v;
    else if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else e.setAttribute(k, v);
  }
  for (const h of hijos) if (h != null) e.append(h);
  return e;
}

// Separa el último grupo "(...)" de un texto, respetando paréntesis anidados.
function ultimoParentesis(s) {
  s = s.trimEnd();
  if (!s.endsWith(")")) return null;
  let prof = 0;
  for (let i = s.length - 1; i >= 0; i--) {
    if (s[i] === ")") prof++;
    else if (s[i] === "(" && --prof === 0) return [s.slice(0, i).trimEnd(), s.slice(i + 1, -1)];
  }
  return null;
}

// Lee un M3U y devuelve [{attrs, nombre, url}]
function leerM3U(texto) {
  const out = [];
  let actual = null;
  for (const linea of texto.split(/\r?\n/)) {
    const l = linea.trim();
    if (l.startsWith("#EXTINF")) {
      const attrs = {};
      const coma = l.search(/,(?=[^"]*$)/);
      const cab = coma >= 0 ? l.slice(0, coma) : l;
      for (const m of cab.matchAll(/([\w-]+)="([^"]*)"/g)) attrs[m[1]] = m[2];
      actual = { attrs, nombre: coma >= 0 ? l.slice(coma + 1).trim() : "" };
    } else if (l && !l.startsWith("#") && actual) {
      actual.url = l;
      out.push(actual);
      actual = null;
    }
  }
  return out;
}

// "18:00 - Equipo A vs Equipo B (DAZN 1) (FHD) (044)"
function leerNombreEvento(nombre) {
  let resto = nombre, calidad = "";
  let p = ultimoParentesis(resto);
  if (p && /^[0-9a-f]{3}$/i.test(p[1])) { resto = p[0]; p = ultimoParentesis(resto); }
  if (p && p[1] in RANGO_CALIDAD) { calidad = p[1]; resto = p[0]; p = ultimoParentesis(resto); }
  let canal = "";
  if (p) { canal = p[1]; resto = p[0]; }
  const m = /^(\d{1,2}:\d{2})\s*-\s*(.*)$/.exec(resto);
  return { hora: m ? m[1] : "", partido: (m ? m[2] : resto).trim(), canal: canal.trim(), calidad };
}

// "DAZN BALONCESTO ** (FHD) (E-38e)"
function calidadCanal(nombre) {
  const m = /\((UHD|FHD|HD|SD)\)/.exec(nombre);
  return m ? m[1] : "";
}

function fechaHora(fecha, hora) {
  const [d, m, a] = fecha.split("/").map(Number);
  const [h, min] = (hora || "00:00").split(":").map(Number);
  return new Date(a, m - 1, d, h, min);
}

// Ordena y numera las opciones: por canal, mejor calidad primero; "opción N" cuenta dentro de cada canal.
function numerarOpciones(lista) {
  const vistos = new Set();
  const unicas = lista.filter((o) => (vistos.has(o.id) ? false : vistos.add(o.id)));
  unicas.forEach((o, i) => (o.orden = i));
  unicas.sort((a, b) =>
    a.canal.localeCompare(b.canal, "es", { numeric: true, sensitivity: "base" }) ||
    RANGO_CALIDAD[a.calidad] - RANGO_CALIDAD[b.calidad] ||
    a.orden - b.orden);
  const cuenta = {};
  for (const o of unicas) o.numero = cuenta[o.canal] = (cuenta[o.canal] || 0) + 1;
  return unicas;
}

// ---------------------------------------------------------------- modelos
function construirEventos(entradas) {
  const mapa = new Map();
  for (const e of entradas) {
    const id = idAcestream(e.url);
    if (!id) continue;
    const [fecha, ...comp] = (e.attrs["group-title"] || "").split(" | ");
    const n = leerNombreEvento(e.nombre);
    const clave = [fecha, n.hora, comp.join(" | "), n.partido].join("¦");
    if (!mapa.has(clave)) {
      mapa.set(clave, { fecha, hora: n.hora, competicion: comp.join(" | ") || "Otros",
        partido: n.partido, inicio: fechaHora(fecha, n.hora), opciones: [] });
    }
    mapa.get(clave).opciones.push({ id, canal: n.canal || "Canal", calidad: n.calidad });
  }
  const eventos = [...mapa.values()];
  for (const ev of eventos) {
    ev.opciones = numerarOpciones(ev.opciones);
    ev.canales = [...new Set(ev.opciones.map((o) => o.canal))];
    ev.busqueda = quitarAcentos([ev.partido, ev.competicion, ...ev.canales].join(" "));
  }
  eventos.sort((a, b) => a.inicio - b.inicio || a.competicion.localeCompare(b.competicion, "es"));
  return eventos;
}

function construirCanales(entradas) {
  const mapa = new Map();
  for (const e of entradas) {
    const id = idAcestream(e.url);
    if (!id) continue;
    // El tvg-id es el nombre normalizado; se le quita la calidad que a veces lleva ("DAZN 1 HD").
    const nombre = (e.attrs["tvg-id"] || e.nombre).trim().replace(/\s+(UHD|FHD|HD|SD|4K)$/i, "");
    if (!mapa.has(nombre)) mapa.set(nombre, { nombre, grupo: e.attrs["group-title"] || "", opciones: [] });
    mapa.get(nombre).opciones.push({ id, canal: nombre, calidad: calidadCanal(e.nombre) });
  }
  const canales = [...mapa.values()];
  for (const c of canales) {
    c.opciones = numerarOpciones(c.opciones);
    c.busqueda = quitarAcentos(c.nombre + " " + c.grupo);
  }
  canales.sort((a, b) => a.nombre.localeCompare(b.nombre, "es", { numeric: true, sensitivity: "base" }));
  return canales;
}

// ---------------------------------------------------------------- carga
async function descargar(urls) {
  let ultimoError;
  for (const url of urls) {
    try {
      const sep = url.includes("?") ? "&" : "?";
      const r = await fetch(url + sep + "t=" + Date.now(), { cache: "no-store" });
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      const texto = await r.text();
      if (!texto.includes("#EXTINF")) throw new Error("lista vacía");
      return texto;
    } catch (e) { ultimoError = e; }
  }
  throw ultimoError;
}

async function cargar() {
  $("#recargar").classList.add("girando");
  const [ev, ca] = await Promise.allSettled([descargar(FUENTES.eventos), descargar(FUENTES.canales)]);
  $("#recargar").classList.remove("girando");
  const fallos = [];
  if (ev.status === "fulfilled") estado.eventos = construirEventos(leerM3U(ev.value)); else fallos.push("eventos");
  if (ca.status === "fulfilled") estado.canales = construirCanales(leerM3U(ca.value)); else fallos.push("canales");
  const hora = new Date().toLocaleTimeString("es-ES", { hour: "2-digit", minute: "2-digit" });
  $("#estado").textContent = fallos.length
    ? `No se pudo cargar: ${fallos.join(" y ")}. Pulsa ↻ para reintentar.`
    : `Listas cargadas a las ${hora}`;
  pintar();
}

// ---------------------------------------------------------------- vista
function etiquetaFecha(d) {
  const hoy = new Date(); hoy.setHours(0, 0, 0, 0);
  const dia = new Date(d); dia.setHours(0, 0, 0, 0);
  const dif = Math.round((dia - hoy) / 86400000);
  const txt = d.toLocaleDateString("es-ES", { weekday: "long", day: "numeric", month: "long" });
  const cap = txt.charAt(0).toUpperCase() + txt.slice(1);
  return dif === 0 ? `Hoy · ${txt}` : dif === 1 ? `Mañana · ${txt}` : dif === -1 ? `Ayer · ${txt}` : cap;
}

// Navegación: cada pestaña tiene dos niveles. Eventos: competiciones -> eventos de una competición.
// Canales: grupos -> canales de un grupo. Al pulsar un evento o canal se abre la hoja de opciones.
function instantanea(hoja = false) {
  return { tab: estado.tab, comp: estado.comp, grupo: estado.grupo, hoja };
}
function navegar(cambio) {
  Object.assign(estado, cambio);
  history.pushState(instantanea(), "");
  window.scrollTo(0, 0);
  pintar();
}

function situacion(ev, ahora) {
  const dif = ahora - ev.inicio.getTime();
  if (dif >= DURACION_MS) return "terminado";
  if (dif >= 0) return "en-juego";
  if (dif >= -PRONTO_MS) return "pronto";
  return "";
}
const TEXTO_ETIQUETA = { "en-juego": "● EN JUEGO", terminado: "TERMINADO", pronto: "EMPIEZA PRONTO" };
const etiqueta = (sit) => (sit ? el("span", { class: "etq " + sit }, TEXTO_ETIQUETA[sit]) : null);

function filaEvento(ev, ahora, conCompeticion) {
  const sit = situacion(ev, ahora);
  const det = (conCompeticion ? ev.competicion + " · " : "") + ev.canales.join(" · ");
  return el("button", { class: "fila" + (sit === "terminado" ? " pasado" : ""), onclick: () => abrir(ev.partido, `${ev.hora} · ${ev.competicion}`, ev.opciones) },
    el("span", { class: "hora" }, ev.hora),
    el("span", { class: "info" },
      el("span", { class: "titulo" }, ev.partido, etiqueta(sit)),
      el("span", { class: "det" }, det)),
    el("span", { class: "num" }, `${ev.opciones.length} ›`));
}

// Eventos agrupados por fecha, en orden de hora (ya vienen ordenados).
function pintarEventosPorFecha(cont, eventos, conCompeticion) {
  const ahora = Date.now();
  let fecha = null;
  for (const ev of eventos) {
    if (ev.fecha !== fecha) {
      fecha = ev.fecha;
      cont.append(el("h2", { class: "fecha" }, etiquetaFecha(ev.inicio)));
    }
    cont.append(filaEvento(ev, ahora, conCompeticion));
  }
}

function filaGrupo(nombre, det, n, sit, onclick) {
  return el("button", { class: "fila", onclick },
    el("span", { class: "info" },
      el("span", { class: "titulo" }, nombre, etiqueta(sit)),
      det ? el("span", { class: "det" }, det) : null),
    el("span", { class: "num" }, `${n} ›`));
}

// La situación "más viva" de una lista: en juego antes que empieza pronto.
function mejorSituacion(sits) {
  return sits.includes("en-juego") ? "en-juego" : sits.includes("pronto") ? "pronto" : "";
}
const activa = (sit) => sit === "en-juego" || sit === "pronto";

// Pinta arriba la sección "Ahora" con los elementos activos y debajo el resto.
function pintarConAhora(cont, items, esActivo, pintarItems, tituloResto) {
  const ahora = items.filter(esActivo);
  const resto = items.filter((x) => !esActivo(x));
  if (ahora.length) {
    cont.append(el("h3", { class: "seccion ahora" }, "En juego o a punto de empezar"));
    pintarItems(ahora);
    if (resto.length) cont.append(el("h3", { class: "seccion" }, tituloResto));
  }
  pintarItems(resto);
}

// Para Canales: situación de cada id de Acestream según los eventos que lo usan.
function situacionPorId(ahora) {
  const mapa = new Map();
  for (const ev of estado.eventos) {
    const sit = situacion(ev, ahora);
    if (!activa(sit)) continue;
    for (const o of ev.opciones) {
      const prev = mapa.get(o.id);
      if (!prev || (prev.sit === "pronto" && sit === "en-juego")) mapa.set(o.id, { sit, ev });
    }
  }
  return mapa;
}
function situacionCanal(c, porId) {
  const hits = c.opciones.map((o) => porId.get(o.id)).filter(Boolean);
  const sit = mejorSituacion(hits.map((h) => h.sit));
  const ev = (hits.find((h) => h.sit === sit) || {}).ev;
  return { sit, ev };
}

function cabeceraNivel(cont, texto) {
  cont.append(el("button", { class: "volver", onclick: () => history.back() }, "‹ Volver"),
    el("h2", { class: "nivel" }, texto));
}

const ordenEs = (a, b) => a.localeCompare(b, "es", { numeric: true, sensitivity: "base" });

function pintar() {
  const cont = $("#lista");
  cont.replaceChildren();
  const f = quitarAcentos(estado.filtro.trim());
  const pasa = (x) => !f || f.split(/\s+/).every((p) => x.busqueda.includes(p));
  const vacio = (hay) => cont.append(el("p", { class: "aviso" }, hay ? "Nada coincide con la búsqueda." : "Todavía no hay nada que mostrar."));
  const ahora = Date.now();
  const activo = (ev) => activa(situacion(ev, ahora));

  if (estado.tab === "eventos") {
    if (estado.comp || f) {
      if (estado.comp) cabeceraNivel(cont, estado.comp);
      const lista = estado.eventos.filter((ev) => (!estado.comp || ev.competicion === estado.comp) && pasa(ev));
      if (!lista.length) return vacio(true);
      const conComp = !estado.comp;
      return pintarConAhora(cont, lista, activo, (evs) => pintarEventosPorFecha(cont, evs, conComp), "Resto de partidos");
    }
    if (!estado.eventos.length) return vacio(false);
    const mapa = new Map();
    for (const ev of estado.eventos) {
      if (!mapa.has(ev.competicion)) mapa.set(ev.competicion, []);
      mapa.get(ev.competicion).push(ev);
    }
    const comps = [...mapa.keys()].sort(ordenEs).map((nombre) => {
      const evs = mapa.get(nombre);
      return { nombre, evs, sit: mejorSituacion(evs.map((ev) => situacion(ev, ahora))) };
    });
    pintarConAhora(cont, comps, (c) => activa(c.sit), (lista) => {
      for (const { nombre, evs, sit } of lista) {
        const proximo = evs.find((ev) => ev.inicio > ahora);
        const det = `${evs.length} ${evs.length === 1 ? "evento" : "eventos"}` +
          (proximo ? ` · próximo: ${etiquetaCorta(proximo.inicio)} ${proximo.hora}` : "");
        cont.append(filaGrupo(nombre, det, evs.length, sit, () => navegar({ comp: nombre })));
      }
    }, "Resto de competiciones");
  } else {
    const porId = situacionPorId(ahora);
    if (estado.grupo || f) {
      if (estado.grupo) cabeceraNivel(cont, estado.grupo);
      const lista = estado.canales.filter((c) => (!estado.grupo || c.grupo === estado.grupo) && pasa(c))
        .map((c) => ({ c, ...situacionCanal(c, porId) }));
      if (!lista.length) return vacio(true);
      return pintarConAhora(cont, lista, (x) => activa(x.sit), (items) => {
        for (const { c, sit, ev } of items) {
          const det = ev ? `${ev.hora} · ${ev.partido}` : (estado.grupo ? "" : c.grupo);
          cont.append(filaGrupo(c.nombre, det, c.opciones.length, sit, () => abrir(c.nombre, c.grupo, c.opciones)));
        }
      }, "Resto de canales");
    }
    if (!estado.canales.length) return vacio(false);
    const mapa = new Map();
    for (const c of estado.canales) {
      if (!mapa.has(c.grupo)) mapa.set(c.grupo, []);
      mapa.get(c.grupo).push(situacionCanal(c, porId).sit);
    }
    const grupos = [...mapa.keys()].sort(ordenEs).map((nombre) => ({ nombre, n: mapa.get(nombre).length, sit: mejorSituacion(mapa.get(nombre)) }));
    pintarConAhora(cont, grupos, (g) => activa(g.sit), (lista) => {
      for (const { nombre, n, sit } of lista) {
        cont.append(filaGrupo(nombre || "Sin grupo", `${n} ${n === 1 ? "canal" : "canales"}`, n, sit, () => navegar({ grupo: nombre })));
      }
    }, "Resto de grupos");
  }
}

function etiquetaCorta(d) {
  const hoy = new Date(); hoy.setHours(0, 0, 0, 0);
  const dia = new Date(d); dia.setHours(0, 0, 0, 0);
  const dif = Math.round((dia - hoy) / 86400000);
  return dif === 0 ? "hoy" : dif === 1 ? "mañana" : d.toLocaleDateString("es-ES", { day: "numeric", month: "numeric" });
}

function abrir(titulo, sub, opciones) {
  $("#hoja-titulo").textContent = titulo;
  $("#hoja-sub").textContent = sub;
  $("#opciones").replaceChildren(...opciones.map((o) =>
    el("li", {}, el("a", { href: `acestream://${o.id}` },
      el("span", {}, `${o.canal} (opción ${o.numero})`),
      o.calidad ? el("span", { class: "cal " + o.calidad }, o.calidad) : null))));
  $("#hoja").hidden = false;
  history.pushState(instantanea(true), "");
}

function marcarPestana() {
  document.querySelectorAll(".tabs button").forEach((x) => x.setAttribute("aria-selected", x.dataset.tab === estado.tab));
}

// ---------------------------------------------------------------- eventos de la página
document.querySelectorAll(".tabs button").forEach((b) => b.addEventListener("click", () => {
  if (b.dataset.tab === estado.tab && !estado.comp && !estado.grupo) return;
  // Pulsar una pestaña lleva siempre a su primera pantalla.
  navegar({ tab: b.dataset.tab, comp: null, grupo: null });
  marcarPestana();
}));
$("#buscar").addEventListener("input", (e) => { estado.filtro = e.target.value; pintar(); });
$("#recargar").addEventListener("click", cargar);
document.querySelectorAll("[data-cerrar]").forEach((b) => b.addEventListener("click", () => history.back()));
window.addEventListener("popstate", (e) => {
  const s = e.state || { tab: "eventos", comp: null, grupo: null, hoja: false };
  $("#hoja").hidden = !s.hoja;
  const cambia = s.tab !== estado.tab || s.comp !== estado.comp || s.grupo !== estado.grupo;
  Object.assign(estado, { tab: s.tab, comp: s.comp, grupo: s.grupo });
  if (cambia) { marcarPestana(); pintar(); }
});
document.addEventListener("keydown", (e) => { if (e.key === "Escape" && !$("#hoja").hidden) history.back(); });
// Las etiquetas cambian con la hora: se repinta cada minuto (sin tocar la hoja abierta).
setInterval(() => { if (document.visibilityState === "visible") pintar(); }, 60 * 1000);
document.addEventListener("visibilitychange", () => { if (document.visibilityState === "visible") pintar(); });

// Ajusta la altura de la cabecera para los títulos de fecha fijos.
const ajustarCabecera = () => document.documentElement.style.setProperty("--alto-cab", $("header").offsetHeight + "px");
window.addEventListener("resize", ajustarCabecera);
ajustarCabecera();

if ("serviceWorker" in navigator) {
  // Si se instala una versión nueva de la app, recargar una vez para usarla.
  const habiaControl = !!navigator.serviceWorker.controller;
  let recargado = false;
  navigator.serviceWorker.addEventListener("controllerchange", () => {
    if (habiaControl && !recargado) { recargado = true; location.reload(); }
  });
  navigator.serviceWorker.register("sw.js", { updateViaCache: "none" })
    .then((reg) => reg.update()).catch(() => {});
}
history.replaceState(instantanea(), "");
cargar();
