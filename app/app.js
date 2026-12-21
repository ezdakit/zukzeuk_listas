"use strict";

// Las listas están en la raíz del repositorio. Primero se piden a GitHub Pages
// (misma web) y, si falla, a raw.githubusercontent.com.
// Versión visible junto al título: sale del ?v= con que index.html carga este script
// (el mismo número que se sube en cada cambio de la app).
const VERSION_APP = "v" + (new URL(document.currentScript.src).searchParams.get("v") || "?");
// En la APK de la tele, también su versión (va en el User-Agent: "KirolEmanaldiakTV/1.0.N").
const APK = (() => { const m = /KirolEmanaldiakTV(?:\/([\d.]+))?/.exec(navigator.userAgent); return m ? m[1] || "antigua" : null; })();
document.getElementById("version").textContent = VERSION_APP + (APK ? ` · APK ${APK}` : "");
const FUENTES = {
  eventos: ["../ezdakit_eventos.m3u", "https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit_eventos.m3u"],
  canales: ["../ezdakit.m3u", "https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit.m3u"],
};
const RANGO_CALIDAD = { UHD: 0, FHD: 1, HD: 2, SD: 3, "": 4 };
// Etiquetas de los eventos: "empieza pronto" en los 30 min antes de la hora,
// "en juego" durante las 2 h 30 min siguientes (margen para retrasos) y "terminado"
// después. Si hay marcador en directo, manda él: en juego mientras no haya terminado
// (aunque pasen las 2 h 30 min, p. ej. prórroga y penaltis) y terminado en cuanto acabe.
const PRONTO_MS = 30 * 60 * 1000;
const DURACION_MS = 2.5 * 3600 * 1000;
const PROXIMOS_MS = 24 * 3600 * 1000;

// Modo TV (lo decide el script de index.html): botones grandes, mando a distancia
// y recarga automática de las listas.
const TV = document.documentElement.classList.contains("tv");
const TAB_INICIO = "ahora";
const RECARGA_TV_MS = 3 * 60 * 1000;

const $ = (s) => document.querySelector(s);
const estado = { tab: TAB_INICIO, comp: null, grupo: null, eventos: [], canales: [], filtro: "" };
// Marcadores en directo (marcador.js): se piden cada minuto mientras haya partidos
// empezados hace menos de VENTANA_VIVO_MS o a punto de empezar.
const VENTANA_VIVO_MS = 4 * 3600 * 1000;
const MARCADOR_MS = 60 * 1000;
const vivo = new Map(); // clave del evento -> { estado: pre|in|post, texto, goles }
const claveEvento = (ev) => ["ev", ev.fecha, ev.hora, ev.competicion, ev.partido].join("¦");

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

// "18:00 - Equipo A vs Equipo B (DAZN 1) (FHD) (044)"; los ids de Icastresana acaban en "(I-044)"
function leerNombreEvento(nombre) {
  let resto = nombre, calidad = "", fuente = "E";
  let p = ultimoParentesis(resto);
  if (p && /^(I-)?[0-9a-f]{3}$/i.test(p[1])) { fuente = /^I-/i.test(p[1]) ? "I" : "E"; resto = p[0]; p = ultimoParentesis(resto); }
  if (p && p[1] in RANGO_CALIDAD) { calidad = p[1]; resto = p[0]; p = ultimoParentesis(resto); }
  let canal = "";
  if (p) { canal = p[1]; resto = p[0]; }
  const m = /^(\d{1,2}:\d{2})\s*-\s*(.*)$/.exec(resto);
  return { hora: m ? m[1] : "", partido: (m ? m[2] : resto).trim(), canal: canal.trim(), calidad, fuente };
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
  // Código fijo de cada opción: E1, E2… (Elcano) e I1, I2… (Icastresana) por canal, en el
  // orden del M3U. No cambia aunque las opciones se reordenen por disponibilidad.
  const porFuente = {};
  for (const o of [...unicas].sort((a, b) => a.orden - b.orden)) {
    const f = o.fuente || "E", k = o.canal + "¦" + f;
    o.codigo = f + (porFuente[k] = (porFuente[k] || 0) + 1);
  }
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
    mapa.get(clave).opciones.push({ id, canal: n.canal || "Canal", calidad: n.calidad, fuente: n.fuente });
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
    mapa.get(nombre).opciones.push({ id, canal: nombre, calidad: calidadCanal(e.nombre), fuente: (/\(([EI])-[0-9a-f]{3}\)\s*$/i.exec(e.nombre) || [0, "E"])[1].toUpperCase() });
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
  actualizarMarcadores(true);
  comprobarEnJuego();
  if (TV) {
    $("#estado").textContent = fallos.length ? `No se pudo cargar: ${fallos.join(" y ")}` : `Listas ${hora}`;
    const foco = document.activeElement;
    if ($("#hoja").hidden && (!foco || foco === document.body)) enfocarInicio();
  }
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
// En la TV, la primera pantalla de cada pestaña ocupa dos pasos del historial: "arriba"
// (foco en las pestañas) y encima "lista" (foco en la lista). Así Atrás desde la lista
// sube primero a las pestañas y solo desde ahí sale de la app (la APK avisa antes).
function conMarcas(s) {
  const h = history.state || {};
  return { ...s, arriba: !!h.arriba, lista: !!h.lista };
}
// reemplazar: cambia la pantalla sin añadir un paso al historial (pestañas en la TV,
// para que Atrás desde una pestaña salga de la app en vez de ir a la anterior).
function navegar(cambio, { reemplazar = false } = {}) {
  guardarFoco();
  Object.assign(estado, cambio);
  if (reemplazar) history.replaceState(conMarcas(instantanea()), ""); else history.pushState(instantanea(), "");
  window.scrollTo(0, 0);
  pintar();
  if (TV && !reemplazar) enfocarInicio();
}

function situacion(ev, ahora) {
  const v = vivo.get(claveEvento(ev));
  if (v && v.estado === "in") return "en-juego";
  if (v && v.estado === "post") return "terminado";
  const dif = ahora - ev.inicio.getTime();
  if (dif >= DURACION_MS) return "terminado";
  if (dif >= 0) return "en-juego";
  if (dif >= -PRONTO_MS) return "pronto";
  return "";
}
const TEXTO_ETIQUETA = { "en-juego": "● EN JUEGO", terminado: "TERMINADO", pronto: "EMPIEZA PRONTO" };
const etiqueta = (sit) => (sit ? el("span", { class: "etq " + sit }, TEXTO_ETIQUETA[sit]) : null);
// Con marcador: "● 2-1 · 67'", "DESCANSO · 1-0", "FINAL · 2-4".
function etiquetaEvento(ev, sit) {
  const v = vivo.get(claveEvento(ev));
  if (!v || v.estado === "pre") return etiqueta(sit);
  const texto = v.estado === "in"
    ? (/descanso/i.test(v.texto) ? `DESCANSO · ${v.goles}` : `● ${v.goles}${v.texto ? " · " + v.texto : ""}`)
    : `${(v.texto || "Final").toUpperCase()}${v.goles ? " · " + v.goles : ""}`;
  return el("span", { class: "etq marcador " + sit }, texto);
}

function filaEvento(ev, ahora, conCompeticion) {
  const sit = situacion(ev, ahora);
  const det = (conCompeticion ? ev.competicion + " · " : "") + ev.canales.join(" · ");
  return el("button", { class: "fila" + (sit === "terminado" ? " pasado" : ""),
    "data-clave": claveEvento(ev), onclick: () => abrir(ev.partido, `${ev.hora} · ${ev.competicion}`, ev.opciones) },
    el("span", { class: "hora" }, ev.hora),
    el("span", { class: "info" },
      el("span", { class: "titulo" }, ev.partido, etiquetaEvento(ev, sit), etiquetaDisp(ev.opciones)),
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

function filaGrupo(nombre, det, n, sit, onclick, clave, opciones) {
  return el("button", { class: "fila", "data-clave": clave, onclick },
    el("span", { class: "info" },
      el("span", { class: "titulo" }, nombre, etiqueta(sit), opciones ? etiquetaDisp(opciones) : null),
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
// Grupos de canales en orden alfabético, con INTERNACIONAL (canales extranjeros) al final.
const ordenGrupos = (a, b) => (a === "INTERNACIONAL") - (b === "INTERNACIONAL") || ordenEs(a, b);

// Repinta la lista. En la TV, si el foco estaba en la lista, vuelve al mismo elemento
// (o al que ocupe su sitio) para que el repintado de cada minuto y la recarga no lo muevan.
function pintar() {
  const lista = $("#lista");
  const act = document.activeElement;
  const enLista = TV && act && lista.contains(act);
  const indice = enLista ? [...lista.querySelectorAll("button")].indexOf(act) : -1;
  pintarContenido();
  if (enLista && !enfocarClave(act.dataset.clave, "nearest")) {
    const botones = lista.querySelectorAll("button");
    if (botones.length) enfocar(botones[Math.min(indice, botones.length - 1)], "nearest");
    else enfocarInicio();
  }
}

function pintarContenido() {
  const cont = $("#lista");
  cont.replaceChildren();
  const f = quitarAcentos(estado.filtro.trim());
  const pasa = (x) => !f || f.split(/\s+/).every((p) => x.busqueda.includes(p));
  const vacio = (hay) => cont.append(el("p", { class: "aviso" }, hay ? "Nada coincide con la búsqueda." : "Todavía no hay nada que mostrar."));
  const ahora = Date.now();
  const activo = (ev) => activa(situacion(ev, ahora));

  if (estado.tab === "ahora") {
    // Lo que está en juego o empieza pronto y, debajo, los siguientes partidos.
    // En el móvil el buscador filtra las dos partes.
    if (!estado.eventos.length) return vacio(false);
    const evs = estado.eventos.filter(pasa);
    if (!evs.length) return vacio(true);
    // Los que empiezan más tarde, arriba.
    const vivos = evs.filter(activo).sort((a, b) => b.inicio - a.inicio);
    // Próximos: todo lo que empieza en las próximas 24 h (antes solo los 12 primeros, y de
    // madrugada la lista se cortaba a media tarde); si hay pocos, al menos los 12 siguientes.
    const siguientes = evs.filter((ev) => ev.inicio > ahora && !activo(ev));
    const enUnDia = siguientes.filter((ev) => ev.inicio - ahora <= PROXIMOS_MS);
    const proximos = enUnDia.length >= 12 ? enUnDia : siguientes.slice(0, 12);
    if (vivos.length) {
      cont.append(el("h3", { class: "seccion ahora" }, "En juego o a punto de empezar"));
      for (const ev of vivos) cont.append(filaEvento(ev, ahora, true));
    } else {
      cont.append(el("p", { class: "aviso" }, f ? "Nada de la búsqueda está en juego ahora." : "Ahora mismo no hay nada en juego."));
    }
    if (proximos.length) {
      cont.append(el("h3", { class: "seccion" }, "Próximos"));
      pintarEventosPorFecha(cont, proximos, true);
    }
    return;
  }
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
        cont.append(filaGrupo(nombre, det, evs.length, sit, () => navegar({ comp: nombre }), "comp¦" + nombre));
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
          cont.append(filaGrupo(c.nombre, det, c.opciones.length, sit, () => abrir(c.nombre, c.grupo, c.opciones), "canal¦" + c.nombre, c.opciones));
        }
      }, "Resto de canales");
    }
    if (!estado.canales.length) return vacio(false);
    const mapa = new Map();
    for (const c of estado.canales) {
      if (!mapa.has(c.grupo)) mapa.set(c.grupo, []);
      mapa.get(c.grupo).push(situacionCanal(c, porId).sit);
    }
    const grupos = [...mapa.keys()].sort(ordenGrupos).map((nombre) => ({ nombre, n: mapa.get(nombre).length, sit: mejorSituacion(mapa.get(nombre)) }));
    pintarConAhora(cont, grupos, (g) => activa(g.sit), (lista) => {
      for (const { nombre, n, sit } of lista) {
        cont.append(filaGrupo(nombre || "Sin grupo", `${n} ${n === 1 ? "canal" : "canales"}`, n, sit, () => navegar({ grupo: nombre }), "grupo¦" + nombre));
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

// Hoja de opciones abierta: { opciones } (para repintarla al llegar resultados del motor).
let hojaAbierta = null;

function abrir(titulo, sub, opciones) {
  $("#hoja-titulo").textContent = titulo;
  $("#hoja-sub").textContent = sub;
  $("#hoja-sub").className = "";
  hojaAbierta = { opciones, movido: false };
  ajustesAbiertos = false;
  Calidad.fijarFoco(opciones.map((o) => o.id));
  pintarOpciones();
  guardarFoco();
  $("#hoja").hidden = false;
  $("#hoja .panel").scrollTop = 0;
  history.pushState(instantanea(true), "");
  if (TV) enfocar($("#opciones a"));
}

// Etiqueta naranja en la lista (solo en la APK con motor): cuántas opciones funcionan
// ("3 ACTIVOS") o "SIN SEÑAL" si se han probado todas y ninguna va.
// Ids marcados a mano como defectuosos (vídeo que se repite, se corta…): pulsación
// larga de OK en la tele, o pulsación larga en el móvil. Duran 2 horas y se quitan igual.
const Defectuosos = (() => {
  const DURA_MS = 2 * 3600 * 1000;
  let marcas = {};
  try { marcas = JSON.parse(localStorage.getItem("idsDefectuosos") || "{}"); } catch (e) { /* sin copia */ }
  const guardar = () => { try { localStorage.setItem("idsDefectuosos", JSON.stringify(marcas)); } catch (e) { /* nada */ } };
  return {
    es: (id) => !!marcas[id] && Date.now() - marcas[id] < DURA_MS,
    cambiar(id) {
      if (this.es(id)) delete marcas[id]; else marcas[id] = Date.now();
      for (const k of Object.keys(marcas)) if (Date.now() - marcas[k] >= DURA_MS) delete marcas[k];
      guardar();
      return this.es(id);
    },
  };
})();

function etiquetaDisp(opciones) {
  if (!Calidad.activo) return null;
  let ok = 0, probadas = 0;
  for (const o of opciones) {
    const r = Calidad.resultado(o.id);
    if (r) { probadas++; if (r.ok && !Defectuosos.es(o.id)) ok++; }
  }
  if (ok) return el("span", { class: "etq activo" }, ok === 1 ? "1 ACTIVO" : `${ok} ACTIVOS`);
  if (probadas && probadas === opciones.length) return el("span", { class: "etq sin-senal" }, "SIN SEÑAL");
  // Mientras se comprueba no se pone nada.
  return null;
}

// Pinta las opciones de la hoja. Con el motor de la tele, las que funcionan van arriba
// (mejor nota de velocidad primero), luego las que aún se están probando y abajo las que no arrancan.
// Cada opción lleva su código fijo (E1, I1…), que no depende del orden.
function marcarDefectuoso(id) {
  const ahora = Defectuosos.cambiar(id);
  avisar(ahora ? "Marcado como KO durante 2 horas" : "Quitada la marca de KO");
  pintarOpciones();
  pintar();
}
// Antes de marcar o desmarcar, se pide confirmación dentro de la ventana de opciones.
function pedirMarcarKO(o) {
  cerrarConfirmar();
  const quitar = Defectuosos.es(o.id);
  const volver = $(`#opciones a[data-id="${o.id}"]`);
  const cerrar = () => { cerrarConfirmar(); if (TV && volver) enfocar($(`#opciones a[data-id="${o.id}"]`) || $("#opciones a")); };
  // Además, durante el primer medio segundo la confirmación no acepta nada.
  const desde = Date.now();
  const si = el("button", { class: "si", onclick: () => {
    if (Date.now() - desde < 500) return;
    cerrarConfirmar(); marcarDefectuoso(o.id);
  } }, quitar ? "Sí, quitar KO" : "Sí, marcar KO");
  const caja = el("div", { id: "confirmar", role: "alertdialog" },
    el("p", {}, quitar ? `¿Quitar la marca KO de ${o.canal} · ${o.codigo}?` : `¿Marcar ${o.canal} · ${o.codigo} como KO durante 2 horas?`),
    el("div", { class: "botones" }, si, el("button", { class: "no", onclick: cerrar }, "Cancelar")));
  $("#hoja .panel").append(caja);
  if (TV) enfocar(si); else si.focus();
}
function cerrarConfirmar() { const c = $("#confirmar"); if (c) c.remove(); }
// Aviso breve abajo en la pantalla.
function avisar(texto) {
  let t = $("#aviso-breve");
  if (!t) { t = el("div", { id: "aviso-breve" }); document.body.append(t); }
  t.textContent = texto;
  t.classList.add("visible");
  clearTimeout(avisar.temporizador);
  avisar.temporizador = setTimeout(() => t.classList.remove("visible"), 2500);
}

function pintarOpciones() {
  if (!hojaAbierta) return;
  const act = document.activeElement;
  const focoId = act && $("#opciones").contains(act) ? act.dataset.id : null;
  const lista = Calidad.ordenar(hojaAbierta.opciones);
  $("#opciones").replaceChildren(...lista.map((o) => {
    const r = Calidad.activo ? Calidad.resultado(o.id) : null;
    const probando = Calidad.activo && !r && Calidad.pendiente(o.id);
    // Nota por velocidad: barras de cobertura y la velocidad media. data-puntos lo lee la APK
    // para ordenar las opciones en el reproductor (nota y, con la misma, velocidad).
    // La nota es la del historial (Calidad.puntuar), no la de la última prueba.
    const p = r && r.ok ? Calidad.puntuar(o.id) : { nota: 0, vel: 0 };
    const nota = p.nota;
    const disp = r ? (r.ok ? el("span", { class: "disp ok vel", title: `${nota} de 5 · ${textoVelocidad(p.vel)} · ${r.peers} peers`,
        "data-puntos": String(nota * 10000 + Math.min(p.vel || 0, 9999)) },
        el("span", { class: "kbs" }, textoVelocidad(p.vel)), barras(nota))
      : el("span", { class: "disp mal", title: "No arranca" }, "NO VA"))
      : probando ? el("span", { class: "disp probando" }, "…") : null;
    const def = Defectuosos.es(o.id);
    return el("li", {}, el("a", { href: `acestream://${o.id}`, "data-id": o.id, class: (r && !r.ok) || def ? "falla" : "",
      // Pulsación larga en el móvil: marcar o desmarcar como defectuoso.
      oncontextmenu: (e) => { e.preventDefault(); pedirMarcarKO(o); },
      onclick: () => {
        Calidad.pausar();
        // Si no se llega a abrir Ace Stream (la página sigue a la vista), se reanuda.
        setTimeout(() => { if (document.visibilityState === "visible") Calidad.reanudar(); }, 10000);
      } },
      // La calidad (FHD, HD…) va con el nombre; a la derecha solo la nota, alineada.
      el("span", {}, `${o.canal} · ${o.codigo}`, o.calidad ? " " : null, o.calidad ? el("small", { class: "cal-nombre " + o.calidad }, o.calidad) : null),
      def ? el("span", { class: "disp ko", title: "Marcado a mano como defectuoso (2 h)" }, "KO") : null,
      disp));
  }));
  const FUENTE = { E: "Elcano", I: "Icastresana", T: "Telegram" };
  const letras = [...new Set(lista.map((o) => (o.codigo || "")[0]).filter((l) => FUENTE[l]))];
  $("#hoja-pie").textContent = [letras.map((l) => `${l} = ${FUENTE[l]}`).join(" · "),
    TV ? "Mantén OK para marcar KO" : "Mantén pulsado para marcar KO"].filter(Boolean).join(" · ");
  // Mientras no se haya movido el cursor, se queda en la primera (la mejor); si ya se
  // ha movido, sigue en la misma opción aunque cambie de sitio.
  if (TV && !$("#hoja").hidden) {
    const e = hojaAbierta.movido && focoId ? $(`#opciones a[data-id="${focoId}"]`) : $("#opciones a");
    if (e) enfocar(e);
  }
}

// ---------------------------------------------------------------- ajustes (APK de la tele)
// Se ven en la misma ventana que las opciones. Cada fila cambia su valor con OK; la APK
// lo guarda y lo aplica (arranca, para o reinicia el motor interno).
let ajustesAbiertos = false;
function leerAjustes() {
  if (!window.KirolMotor || typeof window.KirolMotor.ajustes !== "function") return null;
  try { return JSON.parse(window.KirolMotor.ajustes()); } catch (e) { return null; }
}
const COSAS_DEL_MOTOR = ["interno", "colchon", "conexiones", "reiniciar"];
function filaAjuste(clave, titulo, desc, valores, actual) {
  const valor = valores ? el("span", { class: "valor" }, ...valores.map((v) =>
    el("span", { class: v === actual ? "si" : "" }, v))) : null;
  return el("li", {}, el("button", { class: "ajuste", "data-clave": clave, onclick: () => cambiarAjuste(clave) },
    el("span", { class: "txt" }, el("strong", {}, titulo), desc ? el("small", {}, desc) : null), valor));
}
function filaNumero(clave, titulo, desc, texto) {
  return el("li", {}, el("button", { class: "ajuste", "data-clave": clave, onclick: () => cambiarAjuste(clave) },
    el("span", { class: "txt" }, el("strong", {}, titulo), desc ? el("small", {}, desc) : null),
    el("span", { class: "valor" }, el("span", { class: "flecha" }, "‹"), el("span", { class: "si" }, texto), el("span", { class: "flecha" }, "›"))));
}
function filaAccion(clave, texto, accion) {
  return el("li", {}, el("button", { class: "ajuste accion", "data-clave": clave, onclick: accion }, texto));
}
function pintarAjustes(a, focoClave) {
  const vivo = motorVivoAntes;
  const sub = $("#hoja-sub");
  sub.className = "estado-motor " + (vivo === true ? "ok" : vivo === false ? "ko" : "");
  sub.textContent = `Motor ${a.interno ? "interno" : "externo"} ${vivo === false ? "sin respuesta" : vivo ? "funcionando" : ""}`.trim()
    + ` · puerto ${a.puerto}` + (a.error ? ` · ${a.error}` : "");
  const filas = [el("li", { class: "grupo" }, "MOTOR")];
  if (a.propio) filas.push(filaAjuste("interno", "Motor",
    "Interno: va dentro de la app (Outpace). Externo: AceServe u otra app de Ace Stream.", ["Interno", "Externo"], a.interno ? "Interno" : "Externo"));
  if (a.interno) {
    filas.push(filaNumero("colchon", "Colchón antes de dar vídeo",
      "Menos segundos: la imagen sale antes. Más: menos cortes si la conexión va justa.", a.colchon + " s"));
    filas.push(filaNumero("conexiones", "Conexiones a la vez", "Cuántos usuarios se prueban a la vez al buscar un canal.", String(a.conexiones)));
    filas.push(filaAjuste("caliente", "Dejar lista la mejor opción",
      "Mantiene abierta la opción que mejor va para que el vídeo salga al momento.", ["Sí", "No"], a.caliente ? "Sí" : "No"));
    filas.push(filaAccion("reiniciar", "Reiniciar el motor", () => cambiarAjuste("reiniciar")));
    filas.push(filaAccion("registro", "Ver el registro del motor", verRegistro));
  } else {
    filas.push(filaAccion("aceserve", "Abrir AceServe", () => {
      motorTocado = true;
      try { window.KirolMotor.abrirMotorExterno(); } catch (e) { /* nada */ }
    }));
  }
  filas.push(el("li", { class: "grupo" }, "REPRODUCTOR"));
  filas.push(filaAjuste("reproInterno", "Reproductor",
    a.reproInterno ? "Interno: el de la app, con cambio de opción automático."
      : a.interno ? "Externo: eliges la app (VLC, MX Player…)." : "Externo: la app de Ace Stream / AceServe.",
    ["Interno", "Externo"], a.reproInterno ? "Interno" : "Externo"));
  if (a.reproInterno && a.sinImagen) filas.push(filaNumero("sinImagen", "Espera sin imagen",
    "Segundos que se espera la imagen al abrir una opción antes de pasar a la siguiente.", a.sinImagen + " s"));
  filas.push(el("li", { class: "grupo" }, "VERSIÓN"));
  filas.push(el("li", { class: "dato" }, `App ${VERSION_APP} · APK ${a.version || APK || "?"}`));
  $("#opciones").replaceChildren(...filas);
  $("#hoja-pie").textContent = TV ? "OK cambia el valor · Atrás cierra" : "Toca una fila para cambiar el valor";
  if (TV) enfocar((focoClave && $(`#opciones [data-clave="${focoClave}"]`)) || $("#opciones .ajuste"));
}
function abrirAjustes() {
  const a = leerAjustes();
  if (!a) return;
  cerrarConfirmar();
  guardarFoco();
  if (hojaAbierta) Calidad.fijarFoco(null);
  hojaAbierta = null;
  ajustesAbiertos = true;
  $("#hoja-titulo").textContent = "Ajustes";
  pintarAjustes(a);
  $("#hoja").hidden = false;
  $("#hoja .panel").scrollTop = 0;
  history.pushState(instantanea(true), "");
  if (TV) enfocar($("#opciones .ajuste"));
  vigilarMotor();
}
function cambiarAjuste(clave) {
  let a = null;
  try { a = JSON.parse(window.KirolMotor.cambiarAjuste(clave)); } catch (e) { return; }
  pintarAjustes(a, clave);
  if (COSAS_DEL_MOTOR.includes(clave)) {
    // El motor se para y vuelve a arrancar: se prueba todo de nuevo cuando conteste.
    motorVivoAntes = false;
    Calidad.reiniciar();
    setTimeout(() => { vigilarMotor(); if (ajustesAbiertos) pintarAjustes(leerAjustes() || a, document.activeElement && document.activeElement.dataset.clave); }, 4000);
  }
}
function verRegistro() {
  let texto = "";
  try { texto = window.KirolMotor.logMotor() || "(sin registro todavía)"; } catch (e) { texto = "No se pudo leer el registro."; }
  const pre = el("pre", { class: "registro" }, texto);
  $("#opciones").replaceChildren(
    el("li", {}, el("button", { class: "ajuste accion", "data-clave": "volver", onclick: () => pintarAjustes(leerAjustes() || {}, "registro") }, "Volver a los ajustes")),
    el("li", {}, pre));
  $("#hoja-pie").textContent = "";
  pre.scrollTop = pre.scrollHeight;
  if (TV) enfocar($("#opciones .ajuste"));
}

function marcarPestana() {
  document.querySelectorAll(".tabs button").forEach((x) => x.setAttribute("aria-selected", x.dataset.tab === estado.tab));
}

// ---------------------------------------------------------------- eventos de la página
document.querySelectorAll(".tabs button").forEach((b) => b.addEventListener("click", () => {
  if (b.dataset.tab === estado.tab && !estado.comp && !estado.grupo) return;
  // Pulsar una pestaña lleva siempre a su primera pantalla.
  navegar({ tab: b.dataset.tab, comp: null, grupo: null }, { reemplazar: TV });
  marcarPestana();
}));
$("#buscar").addEventListener("input", (e) => { estado.filtro = e.target.value; pintar(); });
$("#recargar").addEventListener("click", cargar);
// Botón del engranaje (solo en la APK, en la tele y en el móvil): abre los ajustes. Con APK nueva son
// parte de la web (abrirAjustes, más abajo); con la APK de prueba antigua, su pantalla.
if (window.KirolMotor && (typeof window.KirolMotor.ajustes === "function" ||
    (typeof window.KirolMotor.tieneAjustes === "function" && (() => { try { return window.KirolMotor.tieneAjustes(); } catch (e) { return false; } })()))) {
  const b = $("#ajustes");
  b.hidden = false;
  b.addEventListener("click", () => {
    if (typeof window.KirolMotor.ajustes === "function") { abrirAjustes(); return; }
    motorTocado = true; // al volver de ajustes (pudo cambiar el motor) se prueba todo de nuevo
    try { window.KirolMotor.abrirAjustes(); } catch (e) { /* nada */ }
  });
}
// Botón "Motor" (solo en la APK, en la tele y en el móvil): dice si el motor está encendido y, si es
// uno externo (AceServe), abre su app para pararlo y arrancarlo.
// Al volver a la app, las pruebas empiezan de nuevo (ver Calidad.reiniciar).
let motorTocado = false;
let motorVivoAntes = null;
function alVolverDelMotor() {
  if (!motorTocado) return;
  motorTocado = false;
  Calidad.reanudar();
  Calidad.reiniciar();
  vigilarMotor();
}
// La APK la llama al volver a primer plano (por si la página no se entera de que estuvo oculta).
window.alVolverApp = alVolverDelMotor;
if (window.KirolMotor && typeof window.KirolMotor.abrirMotor === "function") {
  const b = $("#abrir-motor");
  b.hidden = false;
  b.addEventListener("click", () => {
    motorTocado = true;
    try { window.KirolMotor.abrirMotor(); } catch (e) { /* nada */ }
  });
  setInterval(vigilarMotor, 10 * 1000);
  vigilarMotor();
}
// Botón VPN (solo en la APK, en la tele y en el móvil): enciende o apaga la VPN de la app, que lleva
// también el tráfico de AceServe. La APK recuerda cómo se dejó. Verde "VPN ON" cuando
// está conectada; sin color "VPN OFF" si no; "VPN …" mientras conecta.
let vpnAntes = null;
function pintarBotonVpn() {
  const b = $("#vpn");
  if (!b || b.hidden) return;
  let e = "off";
  try { e = window.KirolMotor.vpnEstado(); } catch (err) { /* nada */ }
  b.classList.toggle("on", e === "on");
  b.classList.toggle("conectando", e === "conectando");
  b.title = e === "on" ? "VPN encendida" : e === "conectando" ? "VPN conectando…" : "VPN apagada";
  // Al cambiar la VPN, las conexiones del motor cambian: se vuelve a probar todo.
  if (vpnAntes !== null && vpnAntes !== e && e !== "conectando") Calidad.reiniciar();
  vpnAntes = e;
}
window.alCambiarVpn = pintarBotonVpn;
if (window.KirolMotor && typeof window.KirolMotor.vpnEstado === "function") {
  const b = $("#vpn");
  b.hidden = false;
  b.addEventListener("click", () => {
    try { window.KirolMotor.vpnCambiar(); } catch (e) { /* nada */ }
  });
  setInterval(pintarBotonVpn, 3 * 1000);
  pintarBotonVpn();
}
// El botón dice si el motor contesta: punto verde (encendido) o ámbar (apagado).
function tipoMotor() {
  const a = leerAjustes();
  return !a ? "" : a.interno ? "interno" : "externo";
}
// Cuando vuelve a contestar tras estar caído, las pruebas empiezan de nuevo.
function pintarBotonMotor(vivo) {
  const b = $("#abrir-motor");
  if (!b || b.hidden) return;
  b.classList.toggle("ok", vivo);
  const tipo = tipoMotor();
  b.title = `Motor ${tipo}${vivo ? " encendido" : " apagado"}`;
  // INT/EXT bajo el icono: se ve de un vistazo qué motor se está usando.
  const t = $("#tipo-motor");
  if (t) t.textContent = tipo === "interno" ? "INT" : tipo === "externo" ? "EXT" : "";
  b.classList.toggle("con-tipo", !!tipo);
  b.classList.toggle("ko", !vivo);
  const volvio = motorVivoAntes === false && vivo;
  motorVivoAntes = vivo;
  if (volvio) Calidad.reiniciar();
}
function vigilarMotor() {
  if (document.visibilityState !== "visible" || !window.KirolMotor) return;
  let vivo = null;
  try { if (typeof window.KirolMotor.motorVivo === "function") vivo = window.KirolMotor.motorVivo(); } catch (e) { /* nada */ }
  // APK sin motorVivo: se deduce de la última prueba.
  if (vivo === null) vivo = Calidad.ultimo !== "sin-motor";
  pintarBotonMotor(!!vivo);
}
document.querySelectorAll("[data-cerrar]").forEach((b) => b.addEventListener("click", () => history.back()));
window.addEventListener("popstate", (e) => {
  const s = e.state || { tab: TAB_INICIO, comp: null, grupo: null, hoja: false };
  $("#hoja").hidden = !s.hoja;
  if (!s.hoja) { if (hojaAbierta) Calidad.fijarFoco(null); hojaAbierta = null; cerrarConfirmar(); ajustesAbiertos = false; }
  const cambia = s.tab !== estado.tab || s.comp !== estado.comp || s.grupo !== estado.grupo;
  Object.assign(estado, { tab: s.tab, comp: s.comp, grupo: s.grupo });
  if (cambia) { marcarPestana(); pintar(); }
  if (TV && s.arriba) {
    // Último paso antes de salir: el foco sube a las pestañas.
    if (!document.activeElement || !document.activeElement.closest(".tabs")) {
      window.scrollTo(0, 0);
      enfocar($('.tabs button[aria-selected="true"]'));
    }
    return;
  }
  // En la TV se vuelve a la fila desde la que se entró.
  if (TV && !s.hoja && !enfocarClave(s.foco, "center")) enfocarInicio();
});
document.addEventListener("keydown", (e) => { if (!TV && e.key === "Escape" && !$("#hoja").hidden) history.back(); });
// Las etiquetas cambian con la hora: se repinta cada minuto (sin tocar la hoja abierta),
// con los marcadores al día si hay partidos en marcha.
setInterval(() => { if (document.visibilityState === "visible") { pintar(); actualizarMarcadores(); comprobarEnJuego(); } }, MARCADOR_MS);
document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "visible") {
    Calidad.reanudar();
    alVolverDelMotor();
    vigilarMotor();
    pintar(); actualizarMarcadores(); comprobarEnJuego();
  } else Calidad.pausar();
});

// ---------------------------------------------------------------- calidad de los ids (solo en la APK)
// Nota de 1 a 5 por la velocidad media de descarga (KB/s). La da la APK nueva (que además
// quita un punto si se paró); con una APK antigua se saca de su velocidad.
function notaVelocidad(r) {
  if (!r) return 0;
  if (r.nota) return r.nota;
  const v = r.vel || 0;
  return v >= 900 ? 5 : v >= 650 ? 4 : v >= 450 ? 3 : v >= 250 ? 2 : 1;
}
function textoVelocidad(kb) {
  return kb >= 1000 ? `${(kb / 1024).toLocaleString("es-ES", { maximumFractionDigits: 1 })} MB/s` : `${kb} KB/s`;
}
// Cinco barras como la cobertura del móvil: verdes con 3-5, ámbar con 2, roja con 1.
function barras(nota) {
  return el("span", { class: `barras n${nota}`, "aria-hidden": "true" }, ...[1, 2, 3, 4, 5].map(() => el("b")));
}
// La APK expone window.KirolMotor, que pregunta al motor de Ace Stream del aparato
// (127.0.0.1:6878) si un id arranca y con cuántos peers. Se prueban 3 a la vez; el
// resultado vale RECIENTE_MS. Mientras se ve un canal (app en segundo plano) se pausa.
const Calidad = (() => {
  const motor = window.KirolMotor && typeof window.KirolMotor.comprobar === "function" ? window.KirolMotor : null;
  // Un resultado se enseña durante RECIENTE_MS; mientras tanto se va renovando.
  const RECIENTE_MS = 10 * 60 * 1000;
  // Cada cuánto se repite como mucho un mismo id: con un partido abierto, sin parar;
  // en la lista, más despacio.
  const REPETIR_FOCO_MS = 15 * 1000;
  const REPETIR_LISTA_MS = 60 * 1000;
  // La primera vuelta (ids sin resultado) va de 3 en 3; después, de 1 en 1 para no saturar.
  const PRIMERA_VUELTA = 3;
  let aLaVez = PRIMERA_VUELTA, errores = 0, buenos = 0;
  const resultados = new Map(); // id -> { ok, peers, vel, nota, t, h: [{ t, ok, vel, nota, ms }] }
  // Historial: la nota sale de las últimas HIST_N pruebas (de HIST_MS como mucho), no de una sola.
  const HIST_N = 5, HIST_MS = 30 * 60 * 1000;
  // Cortes al ver cada id con el reproductor (id -> [t]): cada uno de la última media hora quita una barra.
  const cortes = new Map();
  // Último orden de cada opción: con la misma nota no se cambian de sitio.
  const ordenPrevio = new Map();
  const enCurso = new Set();
  let lista = [];   // ids de los partidos en juego o a punto
  let foco = null;  // ids del partido o canal abierto: si hay, solo se prueban esos
  let pausado = false, sinMotorHasta = 0, repintar = 0, repintarLista = 0, despertar = 0;
  try {
    const guardado = JSON.parse(localStorage.getItem("calidadIds") || "{}");
    for (const [id, r] of Object.entries(guardado)) if (Date.now() - r.t < RECIENTE_MS) resultados.set(id, r);
    const c = JSON.parse(localStorage.getItem("cortesIds") || "{}");
    for (const [id, ts] of Object.entries(c)) cortes.set(id, ts.filter((t) => Date.now() - t < HIST_MS));
  } catch (e) { /* sin copia */ }
  const mediana = (xs) => { if (!xs.length) return 0; const o = [...xs].sort((a, b) => a - b); return o[Math.floor((o.length - 1) / 2)]; };
  // Nota estable de 1 a 5 (0 si la última prueba no arrancó) y la velocidad que se enseña:
  // mediana de las notas y velocidades de las últimas pruebas buenas; una barra menos si
  // arranca menos del 80 % de las veces (dos si menos de la mitad), si tarda más de 10 s en
  // dar datos, y por cada corte al verlo (como mucho dos).
  function puntuar(id) {
    const r = reciente(id);
    if (!r || !r.ok) return { nota: 0, vel: 0 };
    const h = (r.h || [{ ok: true, vel: r.vel, nota: r.nota }]).filter((x) => !x.t || Date.now() - x.t < HIST_MS).slice(-HIST_N);
    const buenas = h.filter((x) => x.ok);
    const vel = mediana(buenas.map((x) => x.vel || 0));
    let nota = mediana(buenas.map((x) => x.nota || notaVelocidad({ vel: x.vel })));
    if (h.length >= 3) {
      const tasa = buenas.length / h.length;
      if (tasa < 0.8) nota--;
      if (tasa < 0.5) nota--;
    }
    if (mediana(buenas.map((x) => x.ms || 0)) > 10000) nota--;
    nota -= Math.min(2, (cortes.get(id) || []).filter((t) => Date.now() - t < HIST_MS).length);
    return { nota: Math.max(1, Math.min(5, nota)), vel };
  }

  const reciente = (id) => { const r = resultados.get(id); return r && Date.now() - r.t < RECIENTE_MS ? r : null; };
  function guardar() {
    try {
      const obj = {};
      for (const [id, r] of resultados) {
        if (Date.now() - r.t < RECIENTE_MS) obj[id] = r; else resultados.delete(id);
      }
      localStorage.setItem("calidadIds", JSON.stringify(obj));
      const c = {};
      for (const [id, ts] of cortes) { const v = ts.filter((t) => Date.now() - t < HIST_MS); if (v.length) c[id] = v; else cortes.delete(id); }
      localStorage.setItem("cortesIds", JSON.stringify(c));
    } catch (e) { /* lleno o sin permiso */ }
  }
  // Elige qué probar: primero los que no tienen resultado (en orden) y luego el que lleva
  // más tiempo sin probarse, si ya le toca. Los marcados KO no se prueban.
  function siguiente() {
    clearTimeout(despertar);
    if (!motor || pausado) return;
    const ahora = Date.now();
    if (ahora < sinMotorHasta) { despertar = setTimeout(siguiente, sinMotorHasta - ahora + 100); return; }
    const ids = [...new Set(foco || lista)].filter((id) => !Defectuosos.es(id));
    const sinProbar = ids.filter((id) => !reciente(id));
    aLaVez = sinProbar.length ? PRIMERA_VUELTA : 1;
    const repetir = foco ? REPETIR_FOCO_MS : REPETIR_LISTA_MS;
    let proximo = Infinity;
    while (enCurso.size < aLaVez) {
      let elegido = sinProbar.find((id) => !enCurso.has(id));
      if (!elegido) {
        let viejo = null;
        for (const id of ids) {
          if (enCurso.has(id)) continue;
          const r = resultados.get(id);
          if (!viejo || r.t < resultados.get(viejo).t) viejo = id;
        }
        if (!viejo) break;
        const toca = resultados.get(viejo).t + repetir;
        if (toca > ahora) { proximo = toca; break; }
        elegido = viejo;
      }
      enCurso.add(elegido);
      try { motor.comprobar(elegido); } catch (e) { enCurso.delete(elegido); break; }
    }
    if (proximo < Infinity && !enCurso.size) despertar = setTimeout(siguiente, proximo - ahora + 100);
  }
  function cortar() {
    if (!enCurso.size) return;
    enCurso.clear();
    try { motor.cancelar(); } catch (e) { /* nada */ }
  }
  // Respuesta de la APK: { id, estado: ok|mal|cancelado|sin-motor|error, peers, vel, nota }
  // (vel: media en KB/s de los 5 s tras arrancar; nota de 1 a 5, ver notaVelocidad).
  // También llegan aquí, al volver, las pruebas que hizo el reproductor mientras se veía un canal.
  window.resultadoMotor = (r) => {
    if (!r || !r.id) return;
    if (r.estado === "corte") {
      // Se cortó mientras se veía (lo manda el reproductor): no es una prueba.
      cortes.set(r.id, [...(cortes.get(r.id) || []), Date.now()]);
      guardar();
      if (hojaAbierta && !repintar) repintar = setTimeout(() => { repintar = 0; pintarOpciones(); }, 300);
      return;
    }
    const mia = enCurso.delete(r.id);
    if (r.estado === "cancelado") { if (mia) siguiente(); return; }
    Calidad.ultimo = r.estado;
    if (r.estado === "error") errores++;
    if (r.estado === "ok" || r.estado === "mal") buenos++;
    Calidad.estadistica = { errores, respuestas: buenos, aLaVez };
    if (r.detalle) Calidad.detalle = r.detalle;
    mostrarMotor();
    if (r.estado === "sin-motor") pintarBotonMotor(false);
    if (r.estado === "sin-motor") {
      // Motor apagado o sin Ace Stream: se vuelve a intentar en 20 s.
      sinMotorHasta = Date.now() + 20 * 1000;
    } else {
      // ok, mal o error del motor: todo lo que no es "ok" cuenta como que no va.
      const ok = r.estado === "ok", t = Date.now();
      const antes = resultados.get(r.id);
      const h = [...((antes && antes.h) || []), { t, ok, vel: r.vel || 0, nota: ok ? notaVelocidad(r) : 0, ms: r.ms || 0 }]
        .filter((x) => t - x.t < HIST_MS).slice(-HIST_N);
      resultados.set(r.id, { ok, peers: r.peers || 0, vel: r.vel || 0, nota: ok ? notaVelocidad(r) : 0, t, h });
      guardar();
    }
    // Se agrupan los repintados de la hoja para no mover la lista a cada resultado.
    if (hojaAbierta && hojaAbierta.opciones.some((o) => o.id === r.id) && !repintar) {
      repintar = setTimeout(() => { repintar = 0; pintarOpciones(); }, 300);
    }
    // Y la lista de partidos/canales, como mucho una vez cada 2 s.
    if (!repintarLista) repintarLista = setTimeout(() => { repintarLista = 0; pintar(); }, 2000);
    siguiente();
  };

  return {
    activo: !!motor,
    ultimo: null,
    estadistica: { errores: 0, respuestas: 0, aLaVez: PRIMERA_VUELTA },
    detalle: "",
    ocupado: () => enCurso.size > 0,
    cuenta() {
      let ok = 0, total = 0;
      for (const id of resultados.keys()) { const r = reciente(id); if (r) { total++; if (r.ok) ok++; } }
      return { ok, total };
    },
    resultado: reciente,
    puntuar,
    pendiente: (id) => enCurso.has(id) || !reciente(id),
    // Ids de los partidos en juego o a punto (se renueva cada minuto).
    fijarLista(ids) {
      if (!motor) return;
      lista = ids;
      siguiente();
    },
    // Partido o canal abierto (o null al cerrarlo): se cortan las demás pruebas y solo se prueban sus opciones.
    fijarFoco(ids) {
      if (!motor) return;
      foco = ids && ids.length ? ids : null;
      if (foco && [...enCurso].some((id) => !foco.includes(id))) cortar();
      siguiente();
    },
    // Al abrir un canal: el reproductor hace sus propias pruebas; aquí se para todo.
    pausar() {
      if (!motor || pausado) return;
      pausado = true;
      clearTimeout(despertar);
      cortar();
    },
    reanudar() { if (pausado) { pausado = false; siguiente(); } },
    // Tras parar y arrancar el motor (botón AceServe): se olvidan los fallos, que pudieron
    // ser del motor parado, y se vuelve a probar todo enseguida.
    reiniciar() {
      if (!motor) return;
      sinMotorHasta = 0;
      for (const [id, r] of [...resultados]) if (!r.ok) resultados.delete(id);
      guardar();
      cortar();
      pintar();
      if (hojaAbierta) pintarOpciones();
      siguiente();
    },
    // Funcionan (mejor nota y más velocidad primero), sin resultado y no arrancan; si no, el orden de siempre.
    ordenar(opciones) {
      const grupo = (o) => {
        if (Defectuosos.es(o.id)) return 3;
        if (!motor) return 1;
        const r = reciente(o.id); return r ? (r.ok ? 0 : 2) : 1;
      };
      // Con la misma nota se respeta el orden anterior: solo se mueve si cambia una barra.
      const pa = new Map(opciones.map((o) => [o.id, puntuar(o.id)]));
      const orden = opciones.map((o, i) => ({ o, i })).sort((a, b) => {
        const ga = grupo(a.o), gb = grupo(b.o);
        if (ga !== gb) return ga - gb;
        if (ga === 0 && motor) {
          const ra = pa.get(a.o.id), rb = pa.get(b.o.id);
          const oa = ordenPrevio.get(a.o.id), ob = ordenPrevio.get(b.o.id);
          return rb.nota - ra.nota || (oa != null && ob != null ? oa - ob : 0) || rb.vel - ra.vel || a.i - b.i;
        }
        return a.i - b.i;
      }).map((x) => x.o);
      orden.forEach((o, k) => ordenPrevio.set(o.id, k));
      return orden;
    },
  };
})();

// En la tele, bajo la hora (en el móvil, bajo el buscador): en qué está el motor de Ace Stream (una sola línea; el
// detalle, con cuántas pruebas a la vez y los errores, va en el title).
function mostrarMotor() {
  const e = $("#motor");
  if (!e) return;
  const c = Calidad.cuenta(), est = Calidad.estadistica;
  const texto = !Calidad.activo ? ""
    : Calidad.ultimo === "sin-motor" ? "Motor sin respuesta"
    : Calidad.ultimo === "error" ? "Error del motor"
    : c.total ? `${c.ok} de ${c.total} activos`
    : Calidad.ocupado() ? "Comprobando…" : "";
  e.textContent = texto;
  e.title = !Calidad.activo ? "" : [texto, Calidad.ultimo === "error" && Calidad.detalle ? Calidad.detalle : "",
    `${est.aLaVez} a la vez`, est.errores ? `${est.errores} errores, ${est.respuestas} respuestas` : ""].filter(Boolean).join(" · ");
}

// Los partidos en juego o a punto de empezar se comprueban solos; cada minuto se
// añaden los que acaban de entrar y los que llevan más de 10 min sin probar.
function comprobarEnJuego() {
  mostrarMotor();
  if (!Calidad.activo) return;
  const ahora = Date.now();
  const vivos = estado.eventos.filter((ev) => activa(situacion(ev, ahora))).sort((a, b) => b.inicio - a.inicio);
  Calidad.fijarLista(vivos.flatMap((ev) => ev.opciones.map((o) => o.id)));
}

let pidiendoMarcadores = false;
// Pide los marcadores de los partidos empezados en las últimas 12 h que aún no han
// terminado. Cada minuto solo si alguno puede estar en juego (VENTANA_VIVO_MS);
// tras cargar las listas, también para poner el resultado final a los anteriores.
async function actualizarMarcadores(tambienAnteriores = false) {
  if (pidiendoMarcadores || typeof Marcador === "undefined") return;
  const ahora = Date.now();
  const candidatos = estado.eventos.filter((ev) => / vs\.? /i.test(ev.partido) &&
    ev.inicio.getTime() <= ahora + PRONTO_MS && ahora - ev.inicio.getTime() <= 12 * 3600 * 1000 &&
    (vivo.get(claveEvento(ev)) || {}).estado !== "post");
  // Un partido que el marcador da en juego (prórroga, penaltis) se sigue pidiendo
  // aunque se pase de la ventana, hasta que diga que ha terminado.
  const enVentana = candidatos.some((ev) => ahora - ev.inicio.getTime() <= VENTANA_VIVO_MS ||
    (vivo.get(claveEvento(ev)) || {}).estado === "in");
  if (!candidatos.length || (!enVentana && !tambienAnteriores)) return;
  pidiendoMarcadores = true;
  try {
    const lista = await Marcador.descargar(candidatos);
    let cambios = false;
    for (const ev of candidatos) {
      const m = Marcador.emparejar(ev, lista);
      const clave = claveEvento(ev);
      if (m && JSON.stringify(m) !== JSON.stringify(vivo.get(clave))) { vivo.set(clave, m); cambios = true; }
    }
    if (cambios) pintar();
  } catch (e) { /* sin marcadores: se quedan las etiquetas por hora */ }
  finally { pidiendoMarcadores = false; }
}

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
history.replaceState(TV ? { ...instantanea(), arriba: true } : instantanea(), "");
if (TV) iniciarTV();
// En el móvil con la APK, la línea del motor va bajo el buscador.
else if (Calidad.activo) $(".barra").after(el("p", { id: "motor", class: "motor-movil" }));
cargar();

// ---------------------------------------------------------------- TV y mando a distancia
function enfocar(e, bloque = "center") {
  if (!e) return false;
  e.focus({ preventScroll: true });
  // Las filas de arriba de la lista se ven enteras; el resto se centra.
  if ($("#lista").contains(e)) e.scrollIntoView({ block: bloque });
  else verEnPanel(e);
  return true;
}
// En la ventana de opciones (canal o partido con muchos enlaces) la lista se desplaza
// dentro del panel: el enlace con el foco se queda siempre a la vista, con margen
// para ver también el siguiente.
function verEnPanel(e) {
  const panel = e.closest(".panel");
  if (!panel || panel.scrollHeight <= panel.clientHeight) return;
  const p = panel.getBoundingClientRect(), q = e.getBoundingClientRect();
  const margen = Math.min(q.height * 1.2, p.height / 4);
  if (q.bottom > p.bottom - margen) panel.scrollTop += q.bottom - p.bottom + margen;
  else if (q.top < p.top + margen) panel.scrollTop -= p.top + margen - q.top;
}
function enfocarClave(clave, bloque) {
  if (!clave) return false;
  const e = [...$("#lista").querySelectorAll("[data-clave]")].find((x) => x.dataset.clave === clave);
  return enfocar(e, bloque);
}
function enfocarInicio() {
  const primero = $("#lista .fila");
  if (primero) { window.scrollTo(0, 0); primero.focus({ preventScroll: true }); }
  else enfocar($('.tabs button[aria-selected="true"]'));
}
function guardarFoco() {
  if (!TV) return;
  const clave = document.activeElement && document.activeElement.dataset ? document.activeElement.dataset.clave : null;
  if (clave) history.replaceState({ ...history.state, foco: clave }, "");
}

function focables() {
  const raiz = $("#hoja").hidden ? document : $("#hoja .panel");
  return [...raiz.querySelectorAll("button, a[href]")].filter((e) => {
    if (e.closest("[hidden]")) return false;
    const r = e.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  });
}

// Mueve el foco al elemento más cercano en la dirección de la flecha.
function mover(dir) {
  if (hojaAbierta) hojaAbierta.movido = true;
  const lista = focables();
  const act = document.activeElement;
  if (!lista.includes(act)) {
    if ($("#hoja").hidden) enfocarInicio(); else enfocar(lista[0]);
    return;
  }
  const r = act.getBoundingClientRect();
  const cx = r.left + r.width / 2, cy = r.top + r.height / 2;
  let mejor = null, mejorD = Infinity;
  for (const e of lista) {
    if (e === act) continue;
    const q = e.getBoundingClientRect();
    const dx = q.left + q.width / 2 - cx, dy = q.top + q.height / 2 - cy;
    const umbralV = Math.min(r.height, q.height) / 2, umbralH = Math.min(r.width, q.width) / 2;
    let d;
    if (dir === "abajo" && dy > umbralV) d = dy + 3 * Math.abs(dx);
    else if (dir === "arriba" && -dy > umbralV) d = -dy + 3 * Math.abs(dx);
    else if (dir === "derecha" && dx > umbralH && Math.abs(dy) < Math.max(r.height, q.height)) d = dx + 3 * Math.abs(dy);
    else if (dir === "izquierda" && -dx > umbralH && Math.abs(dy) < Math.max(r.height, q.height)) d = -dx + 3 * Math.abs(dy);
    else continue;
    if (d < mejorD) { mejorD = d; mejor = e; }
  }
  if (mejor) enfocar(mejor);
  else if (dir === "arriba" && $("#lista").contains(act)) window.scrollTo(0, 0);
}

const FLECHAS = { ArrowUp: "arriba", ArrowDown: "abajo", ArrowLeft: "izquierda", ArrowRight: "derecha",
  Up: "arriba", Down: "abajo", Left: "izquierda", Right: "derecha" };
// Atrás del mando: Android (GoBack/BrowserBack), Samsung Tizen (10009), LG webOS (461).
const esAtras = (e) => ["GoBack", "BrowserBack", "Backspace", "Escape"].includes(e.key) || e.keyCode === 10009 || e.keyCode === 461;

function iniciarTV() {
  // Las pestañas van arriba, junto al título.
  $("header").insertBefore($(".tabs"), $(".barra"));
  const lado = el("div", { class: "lado" }, el("span", { id: "reloj" }),
    el("span", { class: "linea-estado" }, el("span", { id: "motor" }), $("#estado")));
  $("header").append(lado);
  marcarPestana();
  const reloj = () => { $("#reloj").textContent = new Date().toLocaleTimeString("es-ES", { hour: "2-digit", minute: "2-digit" }); };
  reloj();
  setInterval(reloj, 15 * 1000);
  ajustarCabecera();

  document.addEventListener("keydown", (e) => {
    const dir = FLECHAS[e.key] || { 37: "izquierda", 38: "arriba", 39: "derecha", 40: "abajo" }[e.keyCode];
    if (dir) { e.preventDefault(); mover(dir); return; }
    if (esAtras(e) && (!$("#hoja").hidden || estado.comp || estado.grupo || (history.state || {}).lista)) {
      e.preventDefault();
      history.back();
    }
  });
  // OK en una opción: pulsación corta la abre; mantenerlo pulsado (0,8 s) la marca o
  // desmarca como defectuosa. Por eso la opción se abre al soltar y no al pulsar.
  const esOK = (e) => e.key === "Enter" || e.keyCode === 13 || e.keyCode === 23;
  let pulsada = null, temporizador = 0;
  document.addEventListener("keydown", (e) => {
    // Si se sigue manteniendo OK después de salir la confirmación, las repeticiones de la
    // tecla no cuentan (antes la aceptaban solas): hay que soltar y volver a pulsar.
    if (pulsada === "hecho" && esOK(e)) { e.preventDefault(); e.stopImmediatePropagation(); return; }
    const a = e.target.closest && e.target.closest("#opciones a");
    if (!a || !esOK(e)) return;
    e.preventDefault();
    if (pulsada) return; // repeticiones mientras se mantiene
    pulsada = a;
    temporizador = setTimeout(() => {
      if (pulsada !== a) return;
      pulsada = "hecho";
      const o = hojaAbierta && hojaAbierta.opciones.find((x) => x.id === a.dataset.id);
      if (o) pedirMarcarKO(o);
    }, 800);
  }, true);
  document.addEventListener("keydown", (e) => {
    if (esAtras(e) && $("#confirmar")) {
      e.preventDefault(); e.stopImmediatePropagation();
      $("#confirmar .no").click();
    }
  }, true);
  document.addEventListener("keyup", (e) => {
    if (!esOK(e) || !pulsada) return;
    clearTimeout(temporizador);
    const a = pulsada;
    pulsada = null;
    e.preventDefault();
    if (a !== "hecho") a.click();
  }, true);
  // Paso "arriba"/"lista" del historial (ver conMarcas): al bajar de las pestañas a la
  // lista se añade el paso "lista"; si con las flechas se sube a las pestañas, se quita.
  document.addEventListener("focusin", (e) => {
    const h = history.state || {};
    if (h.arriba && $("#lista").contains(e.target)) history.pushState({ ...instantanea(), lista: true }, "");
    else if (h.lista && e.target.closest(".tabs")) history.back();
  });
  // Listas al día sin tocar nada: se recargan cada pocos minutos y al volver a la app.
  setInterval(() => { if (document.visibilityState === "visible") cargar(); }, RECARGA_TV_MS);
  let oculto = 0;
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "hidden") oculto = Date.now();
    else if (oculto && Date.now() - oculto > 60 * 1000) cargar();
  });
}
