package io.github.ezdakit.pruebamotor;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.StatFs;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import org.acestream.engine.python.PyEmbedded;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Prueba de concepto: arranca el motor de Acestream (ficheros cerrados de
 * acestream.org) dentro de esta APK, sin la app oficial instalada. Si sale
 * bien, el motor responde en http://127.0.0.1:6878 como el de siempre.
 */
public class Principal extends Activity {
    static final String TAG = "PruebaMotor";
    static final String VERSION_NOMBRE = "3.1.51.0";
    static final int VERSION_CODIGO = 301510000;

    private TextView texto;
    private String abi;
    private File dirPrivado;
    private File dirPublico;
    private String uuid;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        texto = new TextView(this);
        texto.setTextSize(12);
        ScrollView sv = new ScrollView(this);
        sv.addView(texto);
        setContentView(sv);

        SharedPreferences p = getSharedPreferences("prueba", MODE_PRIVATE);
        uuid = p.getString("uuid", null);
        if (uuid == null) {
            uuid = UUID.randomUUID().toString();
            p.edit().putString("uuid", uuid).apply();
        }
        new Thread(this::arrancar).start();
    }

    void log(final String s) {
        Log.i(TAG, s);
        runOnUiThread(() -> texto.append(s + "\n"));
    }

    void arrancar() {
        try {
            log("Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), ABIs " + String.join(",", Build.SUPPORTED_ABIS));
            if (!PyEmbedded.cargada) {
                log("FALLO: no carga libpyembedded.so: " + PyEmbedded.errorCarga);
                return;
            }
            abi = PyEmbedded.getCompiledABI();
            log("libpyembedded cargada, ABI " + abi);

            dirPrivado = getFilesDir();
            dirPublico = getExternalFilesDir(null);
            if (dirPublico == null) dirPublico = new File(dirPrivado, "publico");
            dirPublico.mkdirs();
            new File(dirPublico, "tmp").mkdirs();

            desempaquetar();

            File python = new File(dirPrivado, "python/bin/python");
            File script = new File(dirPrivado, "main.py");
            log("python existe: " + python.exists() + ", main.py existe: " + script.exists());
            for (String d : new String[]{"", "python", "python/bin", "python/lib"}) {
                String[] l = new File(dirPrivado, d).list();
                log("ls " + d + ": " + (l == null ? "-" : String.join(" ", l)));
            }
            log("nativeLibraryDir: " + String.join(" ", new File(getApplicationInfo().nativeLibraryDir).list()));
            if (!python.exists() || !script.exists()) {
                listar(dirPrivado, 0);
                return;
            }

            // Servidor RPC al que el motor (Python) llama para pedir datos del aparato.
            final String secreto = UUID.randomUUID().toString();
            final ServerSocket ss = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            new Thread(() -> {
                while (true) {
                    try {
                        final Socket s = ss.accept();
                        new Thread(() -> atenderRpc(s, secreto)).start();
                    } catch (Exception e) {
                        log("RPC accept: " + e);
                        return;
                    }
                }
            }).start();

            String priv = dirPrivado.getAbsolutePath();
            String pub = dirPublico.getAbsolutePath();
            List<String> args = new ArrayList<>();
            args.add(script.getAbsolutePath());
            args.add("--log-file"); args.add(pub + "/acestream.log");
            args.add("--access-token"); args.add(UUID.randomUUID().toString().replace("-", ""));
            args.add("--api-port"); args.add("62062");
            args.add("--http-port"); args.add("6878");

            List<String> env = new ArrayList<>();
            env.add("PYTHONHOME=" + priv + "/python");
            env.add("PYTHONPATH=" + priv + "/python/lib/python2.7/lib-dynload:" + priv + "/python/lib/python27.zip:" + priv + "/python/lib/python2.7");
            env.add("LD_LIBRARY_PATH=" + getApplicationInfo().nativeLibraryDir + ":" + priv + "/python/lib:" + priv + "/python/lib/python2.7/lib-dynload");
            env.add("TEMP=" + pub + "/tmp");
            env.add("ACESTREAM_HOME=" + pub);
            env.add("ANDROID_ROOT=/system");
            env.add("ANDROID_DATA=/data");
            env.add("AP_HOST=127.0.0.1");
            env.add("AP_PORT=" + ss.getLocalPort());
            env.add("AP_HANDSHAKE=" + secreto);

            log("Lanzando el motor...");
            final PyEmbedded py = new PyEmbedded();
            final int[] pid = new int[1];
            FileDescriptor fd = py.runScript(python.getAbsolutePath(), args.toArray(new String[0]),
                    env.toArray(new String[0]), script.getParent(), pid);
            log("Motor arrancado, pid " + pid[0]);

            final InputStream in = new FileInputStream(fd);
            new Thread(() -> {
                try {
                    BufferedReader r = new BufferedReader(new InputStreamReader(in));
                    String l;
                    while ((l = r.readLine()) != null) Log.i(TAG, "[motor] " + l);
                } catch (Exception ignored) { }
            }).start();
            new Thread(() -> {
                int code = py.waitPid(pid[0]);
                log("MOTOR TERMINADO, código " + code);
            }).start();
        } catch (Throwable e) {
            log("FALLO: " + Log.getStackTraceString(e));
        }
    }

    void desempaquetar() throws Exception {
        File marca = new File(dirPrivado, ".desempaquetado");
        if (marca.exists()) { log("Ya desempaquetado"); return; }
        String[] lista = getAssets().list("engine");
        log("assets/engine: " + (lista == null ? "nada" : String.join(", ", lista)));
        if (lista == null) return;
        for (String n : lista) {
            File destino;
            if (n.endsWith(abi + "_private_py.zip") || n.endsWith(abi + "_private_res.zip")) destino = dirPrivado;
            else if (n.endsWith("public_res.zip")) destino = dirPublico;
            else continue;
            int cuantos = descomprimir(getAssets().open("engine/" + n), destino);
            log("Desempaquetado " + n + " (" + cuantos + " ficheros) en " + destino);
        }
        hacerEjecutable(dirPrivado);
        new FileOutputStream(marca).close();
    }

    int descomprimir(InputStream is, File destino) throws Exception {
        int n = 0;
        try (ZipInputStream z = new ZipInputStream(is)) {
            ZipEntry e;
            byte[] buf = new byte[65536];
            String base = destino.getCanonicalPath() + File.separator;
            while ((e = z.getNextEntry()) != null) {
                File f = new File(destino, e.getName());
                if (!f.getCanonicalPath().startsWith(base)) continue;
                if (e.isDirectory()) { f.mkdirs(); continue; }
                f.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(f)) {
                    int c;
                    while ((c = z.read(buf)) > 0) o.write(buf, 0, c);
                }
                n++;
            }
        }
        return n;
    }

    void hacerEjecutable(File f) {
        if (f.isDirectory()) {
            f.setExecutable(true, false);
            f.setReadable(true, false);
            File[] hijos = f.listFiles();
            if (hijos != null) for (File h : hijos) hacerEjecutable(h);
        } else {
            f.setReadable(true, false);
            f.setExecutable(true, false);
        }
    }

    void listar(File f, int nivel) {
        if (nivel > 2) return;
        File[] hijos = f.listFiles();
        if (hijos == null) return;
        for (File h : hijos) {
            log("  " + h.getAbsolutePath() + (h.isDirectory() ? "/" : " " + h.length()));
            if (h.isDirectory()) listar(h, nivel + 1);
        }
    }

    // ---- RPC (mismo protocolo JSON por líneas que usa la app oficial) ----

    void atenderRpc(Socket s, String secreto) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream()), 8192);
            PrintWriter w = new PrintWriter(s.getOutputStream(), true);
            boolean autenticado = false;
            String linea;
            while ((linea = r.readLine()) != null) {
                JSONObject req = new JSONObject(linea);
                int id = req.getInt("id");
                String metodo = req.getString("method");
                JSONArray params = req.optJSONArray("params");
                if (params == null) params = new JSONArray();
                JSONObject resp = new JSONObject();
                resp.put("id", id);
                if (!autenticado) {
                    autenticado = "_authenticate".equals(metodo) && secreto.equals(params.optString(0));
                    resp.put("result", autenticado);
                    resp.put("error", autenticado ? JSONObject.NULL : "Authentication failed!");
                    w.write(resp + "\n"); w.flush();
                    if (!autenticado) { log("RPC: autenticación fallida"); s.close(); return; }
                    continue;
                }
                try {
                    Object res = rpc(metodo, params);
                    resp.put("result", res == null ? JSONObject.NULL : res);
                    resp.put("error", JSONObject.NULL);
                } catch (Exception e) {
                    resp.put("result", JSONObject.NULL);
                    resp.put("error", e.toString());
                }
                Log.i(TAG, "RPC " + metodo + params + " -> " + resp.opt("result") + (resp.isNull("error") ? "" : " ERROR " + resp.opt("error")));
                w.write(resp + "\n"); w.flush();
            }
        } catch (Exception e) {
            Log.i(TAG, "RPC conexión cerrada: " + e);
        }
    }

    Object rpc(String m, JSONArray p) throws Exception {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        switch (m) {
            case "getAceStreamHome": return dirPublico.getAbsolutePath();
            case "getAppDir": return dirPrivado.getAbsolutePath();
            case "getDeviceId": return uuid;
            case "getDisplayLanguage": return Locale.getDefault().getDisplayLanguage();
            case "getAvailableBlocks": return new StatFs(p.getString(0)).getAvailableBlocksLong();
            case "getAvailableBytes": return new StatFs(p.getString(0)).getAvailableBytes();
            case "getFreeBytes": return new StatFs(p.getString(0)).getFreeBytes();
            case "getTotalBytes": return new StatFs(p.getString(0)).getTotalBytes();
            case "getBlockCount": return new StatFs(p.getString(0)).getBlockCountLong();
            case "getBlockSize": return new StatFs(p.getString(0)).getBlockSizeLong();
            case "getFreeBlocks": return new StatFs(p.getString(0)).getFreeBlocksLong();
            case "getTotalMemory": return Runtime.getRuntime().totalMemory();
            case "getMaxMemory": return Runtime.getRuntime().maxMemory();
            case "getMemoryClass": return am.getMemoryClass();
            case "getRAMSize": {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                return mi.totalMem;
            }
            case "getDeviceName": return Build.DEVICE;
            case "getDeviceManufacturer": return Build.MANUFACTURER;
            case "getDeviceModel": return Build.MODEL;
            case "getDeviceProductName": return Build.PRODUCT;
            case "getDeviceABI":
            case "getArch": return abi;
            case "getAppId": return getPackageName();
            case "getAppVersionCode": return VERSION_CODIGO;
            case "getAppVersionName": return VERSION_NOMBRE;
            case "getEngineVersionCode": {
                File f = new File(dirPrivado, "engine_version.json");
                if (!f.exists()) return 0;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                    String l; while ((l = r.readLine()) != null) sb.append(l);
                }
                return new JSONObject(sb.toString()).optInt("version_code", 0);
            }
            case "unzipFile": {
                descomprimir(new FileInputStream(p.getString(0)), new File(p.getString(1)));
                hacerEjecutable(new File(p.getString(1)));
                return true;
            }
            case "logDebug":
            case "makeToast":
            case "showNotification":
            case "showDialog":
            case "openUrlInBrowser":
            case "startInternalActivity":
            case "restartPlayer":
            case "onPlaylistUpdated":
            case "onEPGUpdated":
            case "onSettingsUpdated":
            case "onAuthUpdated":
                return null;
            default:
                log("RPC desconocida: " + m + p);
                throw new Exception("Unknown RPC.");
        }
    }
}
