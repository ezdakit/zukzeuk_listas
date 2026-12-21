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
 * window.resultadoMotor({id, estado, peers, vel, nota}); vel es la media en KB/s
 * de los 5 s tras arrancar y nota va de 1 a 5 (solo si va); estado es ok, mal,
 * cancelado, sin-motor o error.
 */
public class Motor {

    interface Aviso { void resultado(String json); }

    // Con AceServe un id bueno responde en 1-3 s; Outpace (motor interno) tarda más en frío.
    private static long esperaCorta() { return Ajustes.motorInterno() ? 45000 : 8000; }
    static final long MEDIR_MS = 5000;  // tras arrancar, cuánto se mide la velocidad

    /** Nota de 0 a 5 por la velocidad media (KB/s); un punto menos si se paró 2 s o más. */
    static int nota(int kbs, int parados) {
        int n = kbs >= 900 ? 5 : kbs >= 650 ? 4 : kbs >= 450 ? 3 : kbs >= 250 ? 2 : 1;
        if (parados >= 2) n--;
        return Math.max(1, n);
    }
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

    /** La web enseña el engranaje de ajustes si la APK los tiene. */
    @JavascriptInterface
    public boolean tieneAjustes() { return true; }

    /** Ajustes actuales, en JSON (ver Ajustes.json). */
    @JavascriptInterface
    public String ajustes() { return Ajustes.json(); }

    /** Cambia un ajuste al valor siguiente y devuelve los ajustes nuevos. */
    @JavascriptInterface
    public String cambiarAjuste(String clave) {
        Ajustes.cambiar(clave);
        return Ajustes.json();
    }

    /** Final del registro del motor interno, para verlo en la web. */
    @JavascriptInterface
    public String logMotor() {
        android.app.Activity a = actividad;
        if (a == null) return "";
        String error = MotorPropio.ultimoError;
        return (error != null ? "ERROR: " + error + "\n\n" : "") + MotorPropio.finalDelLog(a, 6000);
    }

    /** Abre la app del motor externo (AceServe) aunque se use el interno (desde ajustes). */
    @JavascriptInterface
    public void abrirMotorExterno() {
        final android.app.Activity a = actividad;
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() { abrirAppExterna(a); }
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

    @JavascriptInterface
    public void cancelar() { generacion.incrementAndGet(); }

    void cerrar() {
        generacion.incrementAndGet();
        hilos.shutdownNow();
    }

    private String probar(String id, int gen, long espera) {
        String estado = "mal", cmd = null, detalle = null, statUrl = null;
        int peers = 0, vel = 0, nota = 0;
        // Medida de velocidad tras arrancar: bytes descargados al empezar y al acabar,
        // suma de speed_down (por si el motor no da "downloaded") y segundos parados.
        long bytesIni = -1, bytesFin = -1, tIni = 0, tFin = 0;
        int sumaVel = 0, muestras = 0, parados = 0;
        long arranque = 0; // ms desde pedir el id hasta que llegan datos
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
            // En cuanto va, se mide la velocidad media durante MEDIR_MS (los peers cambian
            // demasiado para decir si una opción va bien; la velocidad, no tanto).
            long okDesde = 0;
            int velAntes = 0;
            long bytesAntes = -1;
            while (System.currentTimeMillis() - t0 < espera || okDesde > 0) {
                if (gen != generacion.get()) { estado = "cancelado"; break; }
                JSONObject s = new JSONObject(get(stat, 5000)).optJSONObject("response");
                if (s != null) {
                    long ahora = System.currentTimeMillis();
                    long bytes = s.optLong("downloaded", -1);
                    int v = s.optInt("speed_down");
                    peers = Math.max(peers, s.optInt("peers"));
                    // Outpace puede dar peers 0 mientras ya descarga: cuenta lo descargado.
                    boolean descarga = v > 0 || bytes > 0;
                    if (bytes > 0) peers = Math.max(peers, 1);
                    if (okDesde == 0 && peers > 0 && descarga) {
                        estado = "ok"; okDesde = ahora; bytesIni = bytes; tIni = ahora; arranque = ahora - t0;
                    } else if (okDesde > 0) {
                        sumaVel += v; muestras++;
                        boolean quieto = bytes >= 0 && bytesAntes >= 0 ? bytes <= bytesAntes : v == 0 && velAntes == 0;
                        if (quieto) parados++;
                        bytesFin = bytes; tFin = ahora;
                    }
                    bytesAntes = bytes; velAntes = v;
                }
                if (okDesde > 0 && System.currentTimeMillis() - okDesde >= MEDIR_MS) break;
                Thread.sleep(1000);
            }
            if ("ok".equals(estado)) {
                if (bytesIni >= 0 && bytesFin > bytesIni && tFin > tIni)
                    vel = (int) ((bytesFin - bytesIni) * 1000 / 1024 / (tFin - tIni));
                else if (muestras > 0) vel = sumaVel / muestras;
                nota = nota(vel, parados);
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
                    && MotorPropio.dejarCaliente(id, nota * 10000 + Math.min(vel, 9999), cmd, statUrl);
            if (cmd != null && !caliente) {
                try { get(cmd + "?method=stop", 3000); } catch (Exception ignorado) { }
            }
        }
        String j = json(id, estado, peers, vel, nota, detalle);
        if (arranque > 0) {
            try { j = new JSONObject(j).put("ms", arranque).toString(); } catch (Exception ignorado) { }
        }
        return j;
    }

    private static String json(String id, String estado, int peers, int vel, String detalle) {
        return json(id, estado, peers, vel, 0, detalle);
    }

    static String json(String id, String estado, int peers, int vel, int nota, String detalle) {
        try {
            JSONObject o = new JSONObject().put("id", id).put("estado", estado).put("peers", peers).put("vel", vel);
            if (nota > 0) o.put("nota", nota);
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
