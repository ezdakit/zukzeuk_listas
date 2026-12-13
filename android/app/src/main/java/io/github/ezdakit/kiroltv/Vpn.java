package io.github.ezdakit.kiroltv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;
import com.wireguard.crypto.KeyPair;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;

/**
 * VPN Cloudflare WARP (gratis) solo para esta app y la del motor (AceServe /
 * Ace Stream): sus conexiones salen por el túnel; el resto de la tele, no.
 * Se enciende y apaga con el botón VPN de la web y se recuerda al reabrir.
 *
 * Cada tele se registra una vez en WARP (como hace la herramienta no oficial
 * wgcf) y guarda su configuración WireGuard. El túnel lo monta la librería
 * oficial de WireGuard. Si algo falla, la app sigue sin VPN.
 */
final class Vpn {
    private static final String TAG = "KirolVpn";
    // Mismos valores que wgcf 2.3.x (imitan a la app oficial 1.1.1.1 de Android).
    private static final String API = "https://api.cloudflareclient.com/v0a5641/reg";
    private static final String AGENTE = "1.1.1.1/6.38.9-5641 (Android 16.0.0)";
    private static final String VERSION_CLIENTE = "a-6.38.9-5641";

    static volatile String estado = "VPN desactivada";
    static volatile boolean activa = false;
    static volatile boolean conectando = false;

    private static GoBackend backend;
    private static final Tunnel TUNEL = new Tunnel() {
        @Override public String getName() { return "warp"; }
        @Override public void onStateChange(State s) {
            if (s != State.UP) activa = false;
            Log.i(TAG, "Túnel " + s);
        }
    };

    private Vpn() { }

    static boolean quiere(Context c) {
        return prefs(c).getBoolean("activa", false);
    }

    static void guardar(Context c, boolean activa) {
        prefs(c).edit().putBoolean("activa", activa).apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("vpn", Context.MODE_PRIVATE);
    }

    /** Monta el túnel (hay que llamarlo fuera del hilo principal). */
    static synchronized void activar(Context c) {
        Context app = c.getApplicationContext();
        conectando = true;
        try {
            estado = "Conectando la VPN…";
            String conf = prefs(app).getString("conf", null);
            if (conf == null) {
                conf = registrar(app);
                prefs(app).edit().putString("conf", conf).apply();
            }
            if (backend == null) backend = new GoBackend(app);
            // Las apps que van por el túnel se ponen en cada arranque (AceServe puede
            // instalarse o cambiar después del registro).
            conf = conf.replaceAll("(?m)^IncludedApplications = .*$", "IncludedApplications = " + apps(app));
            Config config = Config.parse(new ByteArrayInputStream(conf.getBytes(StandardCharsets.UTF_8)));
            backend.setState(TUNEL, Tunnel.State.UP, config);
            estado = "Comprobando la VPN…";
            Log.i(TAG, "Túnel montado para " + apps(app));
            // El túnel tarda un poco en dar paso al tráfico: se comprueba varias veces.
            // Si no pasa nada por él, se quita para que los canales sigan funcionando.
            boolean va = false;
            for (int i = 0; i < 5 && !(va = comprobar()); i++) Thread.sleep(2000);
            activa = va;
            if (!va) {
                backend.setState(TUNEL, Tunnel.State.DOWN, null);
                activa = false;
                estado = "La VPN no conecta: sin VPN por ahora";
                Log.w(TAG, estado);
            }
        } catch (Throwable e) {
            activa = false;
            estado = "VPN no disponible (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
            Log.w(TAG, estado, e);
        } finally {
            conectando = false;
        }
    }

    /** Esta app y las que abren acestream:// (AceServe, Ace Stream), separadas por comas. */
    private static String apps(Context c) {
        java.util.LinkedHashSet<String> p = new java.util.LinkedHashSet<>();
        p.add(c.getPackageName());
        android.content.Intent ver = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("acestream://0000000000000000000000000000000000000000"));
        for (android.content.pm.ResolveInfo r : c.getPackageManager().queryIntentActivities(ver, 0))
            p.add(r.activityInfo.packageName);
        return android.text.TextUtils.join(", ", p);
    }

    /** Pregunta a Cloudflare por dónde salimos (warp=on si va por el túnel). */
    private static boolean comprobar() {
        try {
            HttpsURLConnection con = (HttpsURLConnection) new URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection();
            con.setConnectTimeout(5000);
            con.setReadTimeout(5000);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = con.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            }
            String t = b.toString("UTF-8");
            String warp = "", loc = "";
            for (String l : t.split("\n")) {
                if (l.startsWith("warp=")) warp = l.substring(5);
                if (l.startsWith("loc=")) loc = l.substring(4);
            }
            Log.i(TAG, "Comprobación: warp=" + warp + " país=" + loc);
            if ("on".equals(warp) || "plus".equals(warp)) {
                estado = "VPN WARP activa (salida " + loc + ")";
                return true;
            }
            estado = "VPN montada pero el tráfico no sale por WARP (warp=" + warp + ")";
        } catch (Exception e) {
            Log.w(TAG, "No se pudo comprobar la VPN: " + e);
        }
        return false;
    }

    static synchronized void desactivar() {
        try {
            if (backend != null) backend.setState(TUNEL, Tunnel.State.DOWN, null);
        } catch (Throwable e) {
            Log.w(TAG, "No se pudo cerrar el túnel", e);
        }
        activa = false;
        conectando = false;
        estado = "VPN desactivada";
    }

    /** Registra esta tele en WARP y devuelve la configuración WireGuard (formato wg-quick). */
    private static String registrar(Context c) throws Exception {
        KeyPair claves = new KeyPair();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        JSONObject cuerpo = new JSONObject()
                .put("fcm_token", "")
                .put("install_id", "")
                .put("key", claves.getPublicKey().toBase64())
                .put("locale", "es_ES")
                .put("model", Build.MODEL)
                .put("tos", f.format(new Date()))
                .put("serial_number", "")
                .put("os_version", "16.0.0")
                .put("key_type", "curve25519")
                .put("tunnel_type", "wireguard");

        HttpsURLConnection con = (HttpsURLConnection) new URL(API).openConnection();
        SSLContext tls = SSLContext.getInstance("TLSv1.2");
        tls.init(null, null, null);
        con.setSSLSocketFactory(tls.getSocketFactory());
        con.setConnectTimeout(20000);
        con.setReadTimeout(20000);
        con.setRequestMethod("POST");
        con.setDoOutput(true);
        con.setRequestProperty("User-Agent", AGENTE);
        con.setRequestProperty("CF-Client-Version", VERSION_CLIENTE);
        con.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        try (OutputStream o = con.getOutputStream()) {
            o.write(cuerpo.toString().getBytes(StandardCharsets.UTF_8));
        }
        int codigo = con.getResponseCode();
        String texto;
        try (InputStream in = codigo < 400 ? con.getInputStream() : con.getErrorStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while (in != null && (n = in.read(buf)) > 0) b.write(buf, 0, n);
            texto = b.toString("UTF-8");
        }
        if (codigo >= 300) throw new Exception("registro WARP HTTP " + codigo + ": " + texto);

        JSONObject r = new JSONObject(texto);
        if (r.has("result") && r.optJSONObject("result") != null) r = r.getJSONObject("result");
        JSONObject config = r.getJSONObject("config");
        JSONObject peer = config.getJSONArray("peers").getJSONObject(0);
        JSONObject dir = config.getJSONObject("interface").getJSONObject("addresses");
        String endpoint = endpoint(peer.getJSONObject("endpoint"));
        Log.i(TAG, "Registrado en WARP, servidor " + endpoint);

        return "[Interface]\n"
                + "PrivateKey = " + claves.getPrivateKey().toBase64() + "\n"
                + "Address = " + dir.getString("v4") + "/32"
                + (dir.optString("v6", "").isEmpty() ? "" : ", " + dir.getString("v6") + "/128") + "\n"
                + "DNS = 1.1.1.1, 1.0.0.1\n"
                + "MTU = 1280\n"
                + "IncludedApplications = " + apps(c) + "\n"
                + "\n[Peer]\n"
                + "PublicKey = " + peer.getString("public_key") + "\n"
                + "AllowedIPs = 0.0.0.0/0, ::/0\n"
                + "Endpoint = " + endpoint + "\n"
                + "PersistentKeepalive = 25\n";
    }

    private static String endpoint(JSONObject e) {
        String host = e.optString("host", "");
        if (!host.isEmpty()) return host;
        String ip = e.optString("v4", "");
        if (ip.contains(":")) ip = ip.substring(0, ip.lastIndexOf(':'));
        int puerto = 2408;
        JSONArray p = e.optJSONArray("ports");
        if (p != null && p.length() > 0) puerto = p.optInt(0, 2408);
        return ip + ":" + puerto;
    }
}
