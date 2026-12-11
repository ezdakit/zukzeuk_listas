package io.github.ezdakit.kiroltv;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Llamadas HTTP al motor de Acestream (http://127.0.0.1:6878). */
final class Motor {
    static final int PUERTO = 6878;
    static final String BASE = "http://127.0.0.1:" + PUERTO;

    private Motor() { }

    static boolean responde() {
        try {
            return get(BASE + "/webui/api/service?method=get_version", 2000).has("result");
        } catch (Exception e) {
            return false;
        }
    }

    static JSONObject get(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return new JSONObject(o.toString("UTF-8"));
        } finally {
            c.disconnect();
        }
    }
}
