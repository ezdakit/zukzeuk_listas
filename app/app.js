"use strict";

// Las listas están en la raíz del repositorio. Primero se piden a GitHub Pages
// (misma web) y, si falla, a raw.githubusercontent.com.
const FUENTES = {
  eventos: ["../ezdakit_eventos.m3u", "https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit_eventos.m3u"],
  canales: ["../ezdakit.m3u", "https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit.m3u"],
};
const RANGO_CALIDAD = { UHD: 0, FHD: 1, HD: 2, SD: 3, "": 4 };
const DURACION_DIRECTO_MS = 2.5 * 3600 * 1000;

const $ = (s) => document.querySelector(s);
const estado = { tab: "eventos", eventos: [], canales: [], filtro: "" };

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

function pintar() {
  const cont = $("#lista");
  cont.replaceChildren();
  const f = quitarAcentos(estado.filtro.trim());
  const pasa = (x) => !f || f.split(/\s+/).every((p) => x.busqueda.includes(p));

  if (estado.tab === "eventos") {
    const lista = estado.eventos.filter(pasa);
    if (!lista.length) return cont.append(el("p", { class: "aviso" }, estado.eventos.length ? "Nada coincide con la búsqueda." : "No hay eventos."));
    const ahora = Date.now();
    // Agrupar por fecha y, dentro, por competición (en el orden de su primer evento).
    const porFecha = new Map();
    for (const ev of lista) {
      if (!porFecha.has(ev.fecha)) porFecha.set(ev.fecha, new Map());
      const comps = porFecha.get(ev.fecha);
      if (!comps.has(ev.competicion)) comps.set(ev.competicion, []);
      comps.get(ev.competicion).push(ev);
    }
    for (const comps of porFecha.values()) {
      const primero = comps.values().next().value[0];
      cont.append(el("h2", { class: "fecha" }, etiquetaFecha(primero.inicio)));
      for (const [comp, evs] of comps) {
        cont.append(el("h3", { class: "comp" }, comp));
        for (const ev of evs) {
          const empezado = ev.inicio.getTime() <= ahora;
          const enDirecto = empezado && ahora - ev.inicio.getTime() < DURACION_DIRECTO_MS;
          cont.append(el("button", { class: "fila" + (empezado && !enDirecto ? " pasado" : ""), onclick: () => abrir(ev.partido, `${ev.hora} · ${ev.competicion}`, ev.opciones) },
            el("span", { class: "hora" }, ev.hora),
            el("span", { class: "info" },
              el("span", { class: "titulo" }, ev.partido, enDirecto ? el("span", { class: "vivo" }, "● EN DIRECTO") : null),
              el("span", { class: "det" }, ev.canales.join(" · "))),
            el("span", { class: "num" }, `${ev.opciones.length} ›`)));
        }
      }
    }
  } else {
    const lista = estado.canales.filter(pasa);
    if (!lista.length) return cont.append(el("p", { class: "aviso" }, estado.canales.length ? "Nada coincide con la búsqueda." : "No hay canales."));
    for (const c of lista) {
      cont.append(el("button", { class: "fila", onclick: () => abrir(c.nombre, c.grupo, c.opciones) },
        el("span", { class: "info" }, el("span", { class: "titulo" }, c.nombre), el("span", { class: "det" }, c.grupo)),
        el("span", { class: "num" }, `${c.opciones.length} ›`)));
    }
  }
}

function abrir(titulo, sub, opciones) {
  $("#hoja-titulo").textContent = titulo;
  $("#hoja-sub").textContent = sub;
  $("#opciones").replaceChildren(...opciones.map((o) =>
    el("li", {}, el("a", { href: `acestream://${o.id}` },
      el("span", {}, `${o.canal} (opción ${o.numero})`),
      o.calidad ? el("span", { class: "cal " + o.calidad }, o.calidad) : null))));
  $("#hoja").hidden = false;
  history.pushState({ hoja: true }, "");
}
function cerrar() { if (!$("#hoja").hidden) { $("#hoja").hidden = true; } }

// ---------------------------------------------------------------- eventos de la página
document.querySelectorAll(".tabs button").forEach((b) => b.addEventListener("click", () => {
  estado.tab = b.dataset.tab;
  document.querySelectorAll(".tabs button").forEach((x) => x.setAttribute("aria-selected", x === b));
  window.scrollTo(0, 0);
  pintar();
}));
$("#buscar").addEventListener("input", (e) => { estado.filtro = e.target.value; pintar(); });
$("#recargar").addEventListener("click", cargar);
document.querySelectorAll("[data-cerrar]").forEach((b) => b.addEventListener("click", () => history.back()));
window.addEventListener("popstate", cerrar);
document.addEventListener("keydown", (e) => { if (e.key === "Escape" && !$("#hoja").hidden) history.back(); });
document.addEventListener("visibilitychange", () => { if (document.visibilityState === "visible") pintar(); });

// Ajusta la altura de la cabecera para los títulos de fecha fijos.
const ajustarCabecera = () => document.documentElement.style.setProperty("--alto-cab", $("header").offsetHeight + "px");
window.addEventListener("resize", ajustarCabecera);
ajustarCabecera();

if ("serviceWorker" in navigator) navigator.serviceWorker.register("sw.js").catch(() => {});
cargar();
