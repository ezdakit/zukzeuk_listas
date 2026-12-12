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

    private static final String MOTOR = "http://127.0.0.1:6878";
    private static final long ESPERA_MS = 8000;        // un id bueno responde en 1-3 s
    private static final long ESPERA_LARGA_MS = 20000; // segunda prueba de un id que falló

    private final Aviso aviso;
    private final ExecutorService hilos = Executors.newFixedThreadPool(3);
    // Sube con cancelar(): las comprobaciones de antes se cortan.
    private final AtomicInteger generacion = new AtomicInteger();
    // Cada sesión con su pid: sin él el motor corta la anterior ("got newer download").
    private final AtomicInteger pid = new AtomicInteger();

    Motor(Aviso aviso) { this.aviso = aviso; }

    @JavascriptInterface
    public void comprobar(String id) { lanzar(id, ESPERA_MS); }

    @JavascriptInterface
    public void comprobarLargo(String id) { lanzar(id, ESPERA_LARGA_MS); }

    private void lanzar(final String id, final long espera) {
        if (id == null || !id.matches("[0-9a-f]{40}")) return;
        final int gen = generacion.get();
        try {
            hilos.execute(new Runnable() {
                @Override public void run() { aviso.resultado(probar(id, gen, espera)); }
            });
        } catch (Exception cerrado) { /* app cerrándose */ }
    }

    @JavascriptInterface
    public void cancelar() { generacion.incrementAndGet(); }

    void cerrar() {
        generacion.incrementAndGet();
        hilos.shutdownNow();
    }

    private String probar(String id, int gen, long espera) {
        String estado = "mal", cmd = null;
        int peers = 0, vel = 0;
        long t0 = System.currentTimeMillis();
        try {
            if (gen != generacion.get()) { estado = "cancelado"; return json(id, estado, 0, 0); }
            JSONObject r = new JSONObject(get(MOTOR + "/ace/getstream?id=" + id + "&format=json&pid=kirol" + pid.incrementAndGet(), 8000));
            if (!r.isNull("error")) return json(id, "mal", 0, 0);
            JSONObject resp = r.getJSONObject("response");
            String stat = resp.getString("stat_url");
            cmd = resp.optString("command_url", null);
            while (System.currentTimeMillis() - t0 < espera) {
                if (gen != generacion.get()) { estado = "cancelado"; break; }
                JSONObject s = new JSONObject(get(stat, 5000)).optJSONObject("response");
                if (s != null) {
                    peers = Math.max(peers, s.optInt("peers"));
                    vel = Math.max(vel, s.optInt("speed_down"));
                    if (peers > 0 && vel > 0) { estado = "ok"; break; }
                }
                Thread.sleep(1000);
            }
        } catch (ConnectException e) {
            estado = "sin-motor";
        } catch (InterruptedException e) {
            estado = "cancelado";
        } catch (Exception e) {
            estado = "error";
        } finally {
            if (cmd != null) {
                try { get(cmd + "?method=stop", 3000); } catch (Exception ignorado) { }
            }
        }
        return json(id, estado, peers, vel);
    }

    private static String json(String id, String estado, int peers, int vel) {
        try {
            return new JSONObject().put("id", id).put("estado", estado).put("peers", peers).put("vel", vel).toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String get(String direccion, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(direccion).openConnection();
        c.setConnectTimeout(Math.min(timeout, 3000));
        c.setReadTimeout(timeout);
        try {
            int codigo = c.getResponseCode();
            if (codigo >= 400) throw new Exception("HTTP " + codigo);
            InputStream flujo = c.getInputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(flujo, "UTF-8"));
            StringBuilder s = new StringBuilder();
            for (String l; (l = r.readLine()) != null; ) s.append(l).append('\n');
            return s.toString();
        } finally {
            c.disconnect();
        }
    }
}
