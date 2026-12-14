package io.github.ezdakit.kiroltv;

import android.webkit.JavascriptInterface;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Comprueba ids de Acestream con el motor de Ace Stream del aparato
 * (http://127.0.0.1:6878): abre la sesión unos segundos, mira peers y velocidad
 * y la para. La web lo usa como window.KirolMotor y recibe cada resultado en
 * window.resultadoMotor({id, estado, peers, vel}); estado es ok, mal,
 * cancelado, sin-motor o error.
 */
public class Motor {

    interface Aviso { void resultado(String json); }

    // Con AceServe un id bueno responde en 1-3 s; Outpace (motor interno) tarda más en frío.
    private static long esperaCorta() { return Ajustes.motorInterno() ? 45000 : 8000; }
    private static final long CONTAR_PEERS_MS = 5000;  // tras ir bien, para contar peers
    private static long esperaLarga() { return Ajustes.motorInterno() ? 60000 : 20000; } // segunda prueba de un id que falló

    private final Aviso aviso;
    private final ExecutorService hilos = Executors.newFixedThreadPool(3);
    // Sube con cancelar(): las comprobaciones de antes se cortan.
    private final AtomicInteger generacion = new AtomicInteger();
    // Cada sesión con su pid: sin él el motor corta la anterior ("got newer download").
    private final AtomicInteger pid = new AtomicInteger();

    // Mientras el reproductor propio (APK de prueba) tiene un canal abierto, las
    // comprobaciones esperan para no quitarle ancho de banda al motor.
    static volatile boolean ocupado;
    // Resultados de las pruebas que hace el reproductor mientras se ve un canal; la
    // lista los recibe al volver (Principal.onResume).
    static final java.util.List<String> paraLaLista = java.util.Collections.synchronizedList(new java.util.ArrayList<String>());

    private final boolean esperarReproductor;

    Motor(Aviso aviso) { this(aviso, true); }

    /** esperarReproductor=false: el del propio reproductor, que prueba aunque haya un canal abierto. */
    Motor(Aviso aviso, boolean esperarReproductor) {
        this.aviso = aviso;
        this.esperarReproductor = esperarReproductor;
    }

    @JavascriptInterface
    public void comprobar(String id) { lanzar(id, esperaCorta()); }

    @JavascriptInterface
    public void comprobarLargo(String id) { lanzar(id, esperaLarga()); }

    private void lanzar(final String id, final long espera) {
        if (id == null || !id.matches("[0-9a-f]{40}")) return;
        final int gen = generacion.get();
        try {
            hilos.execute(new Runnable() {
                @Override public void run() { aviso.resultado(probar(id, gen, espera)); }
            });
        } catch (Exception cerrado) { /* app cerrándose */ }
    }

    /** ¿Contesta el motor en 127.0.0.1:6878? (para el botón AceServe OK/KO) */
    @JavascriptInterface
    public boolean motorVivo() {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", Ajustes.puerto()), 1500);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try { s.close(); } catch (Exception ignorado) { }
        }
    }

    // La pantalla principal, para abrir la app del motor desde la web.
    volatile android.app.Activity actividad;

    /** Botón VPN de la web: "on" (conectada y comprobada), "conectando" u "off". */
    @JavascriptInterface
    public String vpnEstado() {
        return Vpn.activa ? "on" : Vpn.conectando ? "conectando" : "off";
    }

    /** Botón VPN de la web: la enciende o la apaga, y se recuerda al reabrir la app. */
    @JavascriptInterface
    public void vpnCambiar() {
        final android.app.Activity a = actividad;
        if (!(a instanceof Principal)) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() { ((Principal) a).cambiarVpn(); }
        });
    }

    /** Abre la app del motor (AceServe), para pararlo y arrancarlo desde ella. */
    @JavascriptInterface
    public void abrirMotor() {
        final android.app.Activity a = actividad;
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() { abrirAppMotor(a); }
        });
    }

    static void abrirAppMotor(android.app.Activity a) {
        // Botón "Motor": con el motor interno no hay app que abrir.
        if (Ajustes.motorInterno()) return;
        abrirAppExterna(a);
    }

    /** ¿Tiene esta APK pantalla de ajustes? (la web enseña entonces el botón de la llave) */
    @JavascriptInterface
    public boolean tieneAjustes() { return BuildConfig.MOTOR_PROPIO; }

    /** Botón de la llave inglesa: abre la pantalla de ajustes. */
    @JavascriptInterface
    public void abrirAjustes() {
        final android.app.Activity a = actividad;
        if (a == null || !BuildConfig.MOTOR_PROPIO) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() { a.startActivity(new android.content.Intent(a, Ajustes.class)); }
        });
    }

    static void abrirAppExterna(android.app.Activity a) {
        android.content.pm.PackageManager pm = a.getPackageManager();
        android.content.Intent ver = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("acestream://0000000000000000000000000000000000000000"));
        String elegido = null;
        for (android.content.pm.ResolveInfo r : pm.queryIntentActivities(ver, 0)) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(a.getPackageName())) continue;
            String nombre = String.valueOf(r.loadLabel(pm)).toLowerCase() + " " + pkg.toLowerCase();
            // Si hay varias (AceServe y Ace Stream), mejor AceServe.
            if (elegido == null || nombre.contains("serve")) elegido = pkg;
            if (nombre.contains("serve")) break;
        }
        android.content.Intent abrir = null;
        if (elegido != null) {
            abrir = pm.getLeanbackLaunchIntentForPackage(elegido);
            if (abrir == null) abrir = pm.getLaunchIntentForPackage(elegido);
        }
        if (abrir == null) {
            android.widget.Toast.makeText(a, "No encuentro AceServe en la tele", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        try { a.startActivity(abrir); } catch (Exception e) {
            android.widget.Toast.makeText(a, "No se pudo abrir AceServe", android.widget.Toast.LENGTH_LONG).show();
        }
    }

    /** APK con motor propio: en vez de abrir AceServe, enseña el final del registro del motor. */
    static void verLogMotor(android.app.Activity a) {
        String error = MotorPropio.ultimoError;
        String texto = (error != null ? "ERROR: " + error + "\n\n" : "") + MotorPropio.finalDelLog(a, 6000);
        android.widget.TextView t = new android.widget.TextView(a);
        t.setText(texto);
        t.setTextSize(11);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setPadding(24, 24, 24, 24);
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(t);
        sv.post(new Runnable() { @Override public void run() { sv.fullScroll(android.view.View.FOCUS_DOWN); } });
        new android.app.AlertDialog.Builder(a)
                .setTitle("Motor Outpace (puerto " + Ajustes.PUERTO_INTERNO + ")")
                .setView(sv)
                .setPositiveButton("Cerrar", null)
                .show();
    }

    @JavascriptInterface
    public void cancelar() { generacion.incrementAndGet(); }

    void cerrar() {
        generacion.incrementAndGet();
        hilos.shutdownNow();
    }

    private String probar(String id, int gen, long espera) {
        String estado = "mal", cmd = null, detalle = null, statUrl = null;
        int peers = 0, vel = 0;
        long t0 = System.currentTimeMillis();
        try {
            while (esperarReproductor && ocupado && gen == generacion.get()) Thread.sleep(1000);
            t0 = System.currentTimeMillis();
            if (gen != generacion.get()) { estado = "cancelado"; return json(id, estado, 0, 0, null); }
            JSONObject r = new JSONObject(get(Ajustes.urlMotor() + "/ace/getstream?id=" + id + "&format=json&pid=kirol" + pid.incrementAndGet(), 8000));
            if (!r.isNull("error")) return json(id, "mal", 0, 0, String.valueOf(r.opt("error")));
            JSONObject resp = r.getJSONObject("response");
            String stat = resp.getString("stat_url");
            statUrl = stat;
            cmd = resp.optString("command_url", null);
            // En cuanto va, se siguen mirando los peers unos segundos más: al principio
            // casi siempre hay solo 1 y el número no diría nada.
            long okDesde = 0;
            while (System.currentTimeMillis() - t0 < espera || okDesde > 0) {
                if (gen != generacion.get()) { estado = "cancelado"; break; }
                JSONObject s = new JSONObject(get(stat, 5000)).optJSONObject("response");
                if (s != null) {
                    peers = Math.max(peers, s.optInt("peers"));
                    vel = Math.max(vel, s.optInt("speed_down"));
                    // Outpace puede dar peers 0 mientras ya descarga: cuenta lo descargado.
                    if (s.optLong("downloaded") > 0) { peers = Math.max(peers, 1); vel = Math.max(vel, 1); }
                    if (peers > 0 && vel > 0 && okDesde == 0) { estado = "ok"; okDesde = System.currentTimeMillis(); }
                }
                if (okDesde > 0 && System.currentTimeMillis() - okDesde >= CONTAR_PEERS_MS) break;
                Thread.sleep(1000);
            }
        } catch (ConnectException e) {
            estado = "sin-motor";
        } catch (InterruptedException e) {
            estado = "cancelado";
        } catch (Exception e) {
            estado = "error";
            detalle = e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            // Con motor propio, la mejor opción que acaba de ir se deja abierta un rato
            // para que, si se elige, el vídeo salga al momento.
            boolean caliente = cmd != null && "ok".equals(estado) && statUrl != null
                    && MotorPropio.dejarCaliente(id, peers, cmd, statUrl);
            if (cmd != null && !caliente) {
                try { get(cmd + "?method=stop", 3000); } catch (Exception ignorado) { }
            }
        }
        return json(id, estado, peers, vel, detalle);
    }

    private static String json(String id, String estado, int peers, int vel, String detalle) {
        try {
            JSONObject o = new JSONObject().put("id", id).put("estado", estado).put("peers", peers).put("vel", vel);
            if (detalle != null) {
                // Texto corto y sin caracteres raros: va dentro de un trozo de JavaScript.
                String d = detalle.replaceAll("[^\\x20-\\x7E\\u00A0-\\u00FF]", " ");
                o.put("detalle", d.length() > 160 ? d.substring(0, 160) : d);
            }
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    static String get(String direccion, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(direccion).openConnection();
        c.setConnectTimeout(Math.min(timeout, 3000));
        c.setReadTimeout(timeout);
        try {
            int codigo = c.getResponseCode();
            InputStream flujo = codigo < 400 ? c.getInputStream() : c.getErrorStream();
            if (codigo >= 400) {
                String cuerpo = "";
                if (flujo != null) {
                    byte[] b = new byte[200];
                    int n = flujo.read(b);
                    if (n > 0) cuerpo = new String(b, 0, n, "UTF-8");
                }
                throw new Exception("HTTP " + codigo + " " + cuerpo);
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(flujo, "UTF-8"));
            StringBuilder s = new StringBuilder();
            for (String l; (l = r.readLine()) != null; ) s.append(l).append('\n');
            return s.toString();
        } finally {
            c.disconnect();
        }
    }
}
