package io.github.ezdakit.kiroltv;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PRUEBA: pantalla para ver qué responde el motor de Ace Stream del aparato
 * (http://127.0.0.1:6878). No forma parte de la app normal.
 *
 * - "Motor": pide la versión del motor.
 * - Pulsar un canal: abre la sesión unos segundos, lee estado/peers/velocidad y la para.
 * - "Probar todos": lo mismo con toda la lista, 3 a la vez, en segundo plano.
 * - "Abrir en Ace Stream": abre el último canal elegido con acestream://; al volver
 *   aquí se lee el estado de ese id SIN pararlo, para ver si se puede saber qué
 *   está reproduciendo Ace Stream.
 */
public class PruebaMotor extends Activity {

    private static final String MOTOR = "http://127.0.0.1:6878";
    private static final String[] LISTAS = {
        "https://ezdakit.github.io/zukzeuk_listas/ezdakit.m3u",
        "https://raw.githubusercontent.com/ezdakit/zukzeuk_listas/main/ezdakit.m3u",
    };
    private static final int ESPERA_S = 20;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService uno = Executors.newSingleThreadExecutor();
    private ExecutorService varios;
    private final AtomicBoolean parar = new AtomicBoolean();
    private final SimpleDateFormat hora = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    private TextView registro;
    private ScrollView registroScroll;
    private LinearLayout lista;
    private final List<String[]> canales = new ArrayList<>(); // {nombre, id}
    private final List<Button> botones = new ArrayList<>();
    private String elegido, elegidoNombre;
    private boolean volviendoDeAce;
    private static volatile int pidSiguiente = 1;

    @Override
    protected void onCreate(Bundle estado) {
        super.onCreate(estado);
        LinearLayout raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);
        raiz.setBackgroundColor(Color.BLACK);
        raiz.setPadding(24, 16, 24, 16);

        LinearLayout barra = new LinearLayout(this);
        barra.addView(boton("Motor", new Runnable() { public void run() { version(); } }));
        barra.addView(boton("Probar todos (3 a la vez)", new Runnable() { public void run() { probarTodos(3); } }));
        barra.addView(boton("Probar todos (de 1 en 1)", new Runnable() { public void run() { probarTodos(1); } }));
        barra.addView(boton("Parar", new Runnable() { public void run() { parar.set(true); log("Parando…"); } }));
        barra.addView(boton("Abrir en Ace Stream", new Runnable() { public void run() { abrirEnAce(); } }));
        barra.addView(boton("Apps Ace Stream", new Runnable() { public void run() { apps(); } }));
        raiz.addView(barra);

        LinearLayout cuerpo = new LinearLayout(this);
        ScrollView izq = new ScrollView(this);
        lista = new LinearLayout(this);
        lista.setOrientation(LinearLayout.VERTICAL);
        izq.addView(lista);
        cuerpo.addView(izq, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        registroScroll = new ScrollView(this);
        registro = new TextView(this);
        registro.setTextColor(Color.rgb(220, 220, 220));
        registro.setTextSize(13);
        registro.setTypeface(android.graphics.Typeface.MONOSPACE);
        registroScroll.addView(registro);
        registroScroll.setFocusable(true);
        cuerpo.addView(registroScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        raiz.addView(cuerpo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(raiz);

        log("Prueba del motor de Ace Stream (" + MOTOR + ")");
        version();
        cargarLista();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (volviendoDeAce && elegido != null) {
            volviendoDeAce = false;
            final String id = elegido, nombre = elegidoNombre;
            parar.set(false);
            log("— De vuelta de Ace Stream: leo el estado de " + nombre + " SIN pararlo");
            uno.execute(new Runnable() { public void run() { probar(id, nombre, false, 10, null); } });
        }
    }

    // ------------------------------------------------------------------ acciones

    private void version() {
        uno.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject r = new JSONObject(get(MOTOR + "/webui/api/service?method=get_version", 5000));
                    log("Motor responde: " + r.toString());
                } catch (Exception e) {
                    log("Motor NO responde: " + e);
                    log("(Si el motor solo arranca con un acestream://, usa \"Abrir en Ace Stream\" y vuelve)");
                }
            }
        });
    }

    private void probarTodos(int aLaVez) {
        if (canales.isEmpty()) { log("La lista aún no ha cargado"); return; }
        parar.set(false);
        synchronized (this) { buenos = 0; total = 0; }
        if (varios != null) varios.shutdownNow();
        varios = Executors.newFixedThreadPool(aLaVez);
        final long t0 = System.currentTimeMillis();
        log("— Probando " + canales.size() + " canales, " + aLaVez + " a la vez (la pantalla sigue respondiendo)");
        final int[] quedan = { canales.size() };
        for (int i = 0; i < canales.size(); i++) {
            final String[] c = canales.get(i);
            final Button b = botones.get(i);
            varios.execute(new Runnable() {
                public void run() {
                    if (!parar.get()) probar(c[1], c[0], true, ESPERA_S, b);
                    resumen(c[1]);
                    synchronized (quedan) {
                        if (--quedan[0] == 0) log("— Terminado en " + (System.currentTimeMillis() - t0) / 1000 + " s: "
                            + buenos + " de " + total + " funcionan");
                    }
                }
            });
        }
    }

    private void abrirEnAce() {
        if (elegido == null) { log("Elige antes un canal de la lista (pulsándolo)"); return; }
        log("Abriendo " + elegidoNombre + " en Ace Stream. Cuando lo veas (o se quede esperando), vuelve aquí con Atrás.");
        volviendoDeAce = true;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("acestream://" + elegido)));
        } catch (Exception e) {
            volviendoDeAce = false;
            log("No se pudo abrir: " + e);
        }
    }

    private void apps() {
        StringBuilder s = new StringBuilder("Apps que abren acestream://:");
        for (android.content.pm.ResolveInfo ri : getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_VIEW, Uri.parse("acestream://" + "0000000000000000000000000000000000000000")), 0)) {
            s.append("\n  ").append(ri.activityInfo.packageName).append(" / ").append(ri.activityInfo.name)
             .append("  (").append(ri.loadLabel(getPackageManager())).append(")");
        }
        s.append("\nApps instaladas con \"ace\" en el nombre:");
        for (ApplicationInfo a : getPackageManager().getInstalledApplications(0)) {
            if (a.packageName.toLowerCase(Locale.ROOT).contains("ace")) {
                s.append("\n  ").append(a.packageName).append("  (").append(getPackageManager().getApplicationLabel(a)).append(")");
            }
        }
        log(s.toString());
    }

    private int buenos, total;

    private synchronized void resumen(String id) { total++; }

    // ------------------------------------------------------------------ prueba de un id

    /** Abre la sesión del id, sigue su estado hasta segundos y, si cerrar, la para. */
    private void probar(String id, String nombre, boolean cerrar, int segundos, final Button b) {
        long t0 = System.currentTimeMillis();
        String corto = id.substring(0, Math.min(8, id.length()));
        poner(b, "… " + nombre);
        String cmd = null, estado = "?";
        int peers = 0, vel = 0;
        try {
            // Cada comprobación con su pid: sin él, el motor corta la anterior ("got newer download").
            // Al volver de Ace Stream (cerrar=false) se pide sin pid, para ver si da la sesión de Ace Stream.
            String pid = cerrar ? "&pid=kirol" + (pidSiguiente++) : "";
            JSONObject r = new JSONObject(get(MOTOR + "/ace/getstream?id=" + id + "&format=json" + pid, 30000));
            if (!r.isNull("error")) {
                log("✗ " + corto + " " + nombre + ": error del motor: " + r.get("error"));
                poner(b, "✗ " + nombre + "  (error)");
                return;
            }
            JSONObject resp = r.getJSONObject("response");
            String stat = resp.getString("stat_url");
            cmd = resp.optString("command_url", null);
            if (!cerrar) log("  getstream: " + resp.toString());
            while (System.currentTimeMillis() - t0 < segundos * 1000L && !parar.get()) {
                JSONObject s = new JSONObject(get(stat, 10000));
                JSONObject sr = s.optJSONObject("response");
                if (sr != null) {
                    estado = sr.optString("status", "?");
                    peers = Math.max(peers, sr.optInt("peers"));
                    vel = Math.max(vel, sr.optInt("speed_down"));
                    if (!cerrar) log("  " + sr.toString());
                } else if (!cerrar) {
                    log("  stat: " + s.toString());
                }
                if (cerrar && peers > 0 && vel > 0) break;
                Thread.sleep(cerrar ? 1500 : 2000);
            }
        } catch (Exception e) {
            estado = "excepción: " + e.getMessage();
        } finally {
            if (cerrar && cmd != null) {
                try { get(cmd + "?method=stop", 5000); } catch (Exception ignorado) { }
            }
        }
        long s = (System.currentTimeMillis() - t0) / 1000;
        boolean ok = peers > 0 && vel > 0;
        if (ok && cerrar && b != null) synchronized (this) { buenos++; }
        String res = (ok ? "✓ " : "✗ ") + "peers " + peers + "  " + vel + " KB/s  " + estado + "  " + s + " s";
        log(res + "  " + corto + " " + nombre);
        poner(b, res + "  " + nombre);
    }

    // ------------------------------------------------------------------ lista de canales

    private void cargarLista() {
        uno.execute(new Runnable() {
            public void run() {
                String texto = null;
                for (String u : LISTAS) {
                    try { texto = get(u, 15000); break; } catch (Exception e) { log("Lista: " + u + " falló: " + e.getMessage()); }
                }
                if (texto == null) return;
                Pattern p = Pattern.compile("#EXTINF[^\\n]*,([^\\n]*)\\n[^\\n]*id=([0-9a-fA-F]{40})");
                Matcher m = p.matcher(texto.replace("\r", ""));
                final List<String[]> nuevos = new ArrayList<>();
                while (m.find()) nuevos.add(new String[] { m.group(1).trim(), m.group(2) });
                ui.post(new Runnable() {
                    public void run() {
                        canales.addAll(nuevos);
                        for (final String[] c : nuevos) {
                            final Button b = new Button(PruebaMotor.this);
                            b.setText(c[0]);
                            b.setAllCaps(false);
                            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                            b.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) {
                                    elegido = c[1];
                                    elegidoNombre = c[0];
                                    parar.set(false);
                                    log("Elegido: " + c[0] + " (" + c[1] + ")");
                                    uno.execute(new Runnable() { public void run() { probar(c[1], c[0], true, ESPERA_S, b); } });
                                }
                            });
                            botones.add(b);
                            lista.addView(b);
                        }
                        log(nuevos.size() + " canales cargados. Pulsa uno para probarlo.");
                        if (!botones.isEmpty()) botones.get(0).requestFocus();
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ utilidades

    private Button boton(String texto, final Runnable accion) {
        Button b = new Button(this);
        b.setText(texto);
        b.setAllCaps(false);
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { accion.run(); } });
        return b;
    }

    private void poner(final Button b, final String texto) {
        if (b == null) return;
        ui.post(new Runnable() { public void run() { b.setText(texto); } });
    }

    private void log(final String linea) {
        final String l = hora.format(new Date()) + " " + linea + "\n";
        ui.post(new Runnable() {
            public void run() {
                registro.append(l);
                registroScroll.post(new Runnable() { public void run() { registroScroll.fullScroll(View.FOCUS_DOWN); } });
            }
        });
    }

    private static String get(String direccion, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(direccion).openConnection();
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        try {
            int codigo = c.getResponseCode();
            java.io.InputStream flujo = codigo < 400 ? c.getInputStream() : c.getErrorStream();
            if (flujo == null) throw new Exception("HTTP " + codigo);
            BufferedReader r = new BufferedReader(new InputStreamReader(flujo, "UTF-8"));
            StringBuilder s = new StringBuilder();
            for (String l; (l = r.readLine()) != null; ) s.append(l).append('\n');
            if (codigo >= 400) throw new Exception("HTTP " + codigo + ": " + s.toString().trim());
            return s.toString();
        } finally {
            c.disconnect();
        }
    }

    @Override
    protected void onDestroy() {
        parar.set(true);
        uno.shutdownNow();
        if (varios != null) varios.shutdownNow();
        super.onDestroy();
    }
}
