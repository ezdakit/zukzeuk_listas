package io.github.ezdakit.kiroltv;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.StatFs;
import android.util.Log;

import org.acestream.engine.python.PyEmbedded;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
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
 * Motor de Acestream dentro de la propia APK. La parte cerrada del motor
 * (libpyembedded.so, libpython38.so y los zips de Python) se baja al compilar
 * de la APK oficial "Ace Stream Core" (ver android/descargar-motor.sh).
 *
 * Arranca el motor como un proceso hijo y responde a las llamadas RPC que hace
 * (datos del aparato). El motor queda en http://127.0.0.1:6878, como siempre.
 * Si en ese puerto ya hay un motor (la app oficial), no arranca el nuestro.
 */
public class MotorServicio extends Service {
    static final String TAG = "KirolMotor";
    private static final String CANAL = "motor";
    // Versión del motor que declaramos (la de la APK oficial de la que sale).
    private static final String VERSION_NOMBRE = "3.1.80.0";
    private static final int VERSION_CODIGO = 301800012;

    /** Estado para mostrar en el reproductor. */
    static volatile String estado = "Arrancando el motor…";

    private static volatile boolean enMarcha = false;
    private static volatile int generacion = 0;
    private volatile int pid = -1;
    private volatile boolean parar = false;
    private ServerSocket rpc;
    private String abi;
    private File dirPrivado;
    private File dirPublico;
    private String uuid;

    static void arrancar(Context c) {
        Intent i = new Intent(c, MotorServicio.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            Log.w(TAG, "No se pudo arrancar el servicio del motor", e);
        }
    }

    static void detener(Context c) {
        c.stopService(new Intent(c, MotorServicio.class));
    }

    /** Para el motor y lo vuelve a arrancar (p. ej. al encender o apagar la VPN). */
    static void reiniciar(Context c) throws InterruptedException {
        detener(c);
        for (int i = 0; i < 20 && Motor.responde(); i++) Thread.sleep(500);
        Thread.sleep(500);
        arrancar(c);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        primerPlano();
        if (!enMarcha) {
            enMarcha = true;
            parar = false;
            final int mia = ++generacion;
            new Thread(() -> bucle(mia), "motor").start();
        }
        return START_STICKY;
    }

    private void primerPlano() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CANAL, "Motor de vídeo", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CANAL);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setContentTitle(getString(R.string.app_name))
                .setContentText("Motor de vídeo en marcha")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, n);
    }

    @Override
    public void onDestroy() {
        parar = true;
        enMarcha = false;
        if (pid > 0) android.os.Process.killProcess(pid);
        try { if (rpc != null) rpc.close(); } catch (Exception ignored) { }
        super.onDestroy();
    }

    /** Arranca el motor y lo vuelve a arrancar si se cae (como mucho 5 veces). */
    private void bucle(int mia) {
        try {
            if (Motor.responde()) {
                estado = "Usando el motor de Ace Stream ya instalado";
                Log.i(TAG, estado);
                return;
            }
            preparar();
            for (int intento = 0; intento < 5 && !parar; intento++) {
                int codigo = lanzar();
                if (parar) break;
                Log.w(TAG, "El motor ha terminado (código " + codigo + "), se vuelve a arrancar");
                estado = "El motor se ha parado, arrancándolo otra vez…";
                Thread.sleep(3000);
            }
        } catch (Throwable e) {
            estado = "No se pudo arrancar el motor: " + e.getMessage();
            Log.e(TAG, "Fallo del motor", e);
        } finally {
            if (mia == generacion) enMarcha = false;
        }
    }

    private void preparar() throws Exception {
        if (!PyEmbedded.cargada) throw new Exception("falta libpyembedded (" + PyEmbedded.errorCarga + ")");
        abi = PyEmbedded.getCompiledABI();
        dirPrivado = getFilesDir();
        dirPublico = getExternalFilesDir(null);
        if (dirPublico == null) dirPublico = new File(dirPrivado, "publico");
        new File(dirPublico, "tmp").mkdirs();

        SharedPreferences p = getSharedPreferences("motor", MODE_PRIVATE);
        uuid = p.getString("uuid", null);
        if (uuid == null) {
            uuid = UUID.randomUUID().toString();
            p.edit().putString("uuid", uuid).apply();
        }

        // Se desempaqueta la primera vez y cada vez que se actualiza la APK.
        long version = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
        File marca = new File(dirPrivado, ".motor");
        String hecho = marca.exists() ? leer(marca) : "";
        if (!hecho.equals(String.valueOf(version)) || !new File(dirPrivado, "main.py").exists()) {
            estado = "Preparando el motor (solo la primera vez)…";
            Log.i(TAG, estado + " ABI " + abi);
            String[] lista = getAssets().list("engine");
            if (lista != null) for (String n : lista) {
                File destino;
                if (n.equals(abi + "_private_py.zip") || n.equals(abi + "_private_res.zip")) destino = dirPrivado;
                else if (n.equals("public_res.zip")) destino = dirPublico;
                else continue;
                descomprimir(getAssets().open("engine/" + n), destino);
            }
            hacerLegible(dirPrivado);
            try (OutputStream o = new FileOutputStream(marca)) { o.write(String.valueOf(version).getBytes()); }
        }
    }

    private int lanzar() throws Exception {
        final String secreto = UUID.randomUUID().toString();
        if (rpc == null) {
            rpc = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            new Thread(() -> {
                while (!parar) {
                    try {
                        final Socket s = rpc.accept();
                        new Thread(() -> atenderRpc(s)).start();
                    } catch (Exception e) {
                        return;
                    }
                }
            }, "motor-rpc").start();
        }
        secretoRpc = secreto;

        String priv = dirPrivado.getAbsolutePath();
        String pub = dirPublico.getAbsolutePath();
        String libs = getApplicationInfo().nativeLibraryDir;
        File python = new File(libs, "libpython38.so");
        File script = new File(dirPrivado, "main.py");

        List<String> args = new ArrayList<>();
        args.add(script.getAbsolutePath());
        args.add("--log-file"); args.add(pub + "/acestream.log");
        args.add("--access-token"); args.add(UUID.randomUUID().toString().replace("-", ""));
        args.add("--api-port"); args.add("62062");
        args.add("--http-port"); args.add(String.valueOf(Motor.PUERTO));

        List<String> env = new ArrayList<>();
        env.add("PYTHONHOME=" + priv + "/python");
        env.add("PYTHONPATH=" + priv + "/python/lib:" + priv + "/python/lib/modules:" + priv + "/python/lib/stdlib.zip:" + priv);
        env.add("LD_LIBRARY_PATH=" + priv + "/python/lib:" + libs);
        env.add("TEMP=" + pub + "/tmp");
        env.add("ACESTREAM_HOME=" + pub);
        env.add("ANDROID_ROOT=/system");
        env.add("ANDROID_DATA=/data");
        env.add("AP_HOST=127.0.0.1");
        env.add("AP_PORT=" + rpc.getLocalPort());
        env.add("AP_HANDSHAKE=" + secreto);

        PyEmbedded py = new PyEmbedded();
        int[] p = new int[1];
        int res = py.runScript(this, python.getAbsolutePath(), args.toArray(new String[0]),
                env.toArray(new String[0]), script.getParent(), pub + "/acestream_std.log", p);
        if (res < 0) throw new Exception("runScript devuelve " + res);
        pid = p[0];
        estado = "Motor en marcha";
        Log.i(TAG, "Motor arrancado, pid " + pid);
        int codigo = py.waitPid(pid);
        pid = -1;
        return codigo;
    }

    private static String leer(File f) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String l;
            while ((l = r.readLine()) != null) sb.append(l);
        } catch (Exception ignored) { }
        return sb.toString().trim();
    }

    private static void descomprimir(InputStream is, File destino) throws Exception {
        String base = destino.getCanonicalPath() + File.separator;
        try (ZipInputStream z = new ZipInputStream(is)) {
            ZipEntry e;
            byte[] buf = new byte[65536];
            while ((e = z.getNextEntry()) != null) {
                File f = new File(destino, e.getName());
                if (!f.getCanonicalPath().startsWith(base)) continue;
                if (e.isDirectory()) { f.mkdirs(); continue; }
                f.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(f)) {
                    int c;
                    while ((c = z.read(buf)) > 0) o.write(buf, 0, c);
                }
            }
        }
    }

    private static void hacerLegible(File f) {
        f.setReadable(true, false);
        f.setExecutable(true, false);
        File[] hijos = f.listFiles();
        if (hijos != null) for (File h : hijos) hacerLegible(h);
    }

    // ---- RPC: mismo protocolo JSON por líneas que usa la app oficial ----

    private volatile String secretoRpc;

    private void atenderRpc(Socket s) {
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
                    autenticado = "_authenticate".equals(metodo) && secretoRpc != null && secretoRpc.equals(params.optString(0));
                    resp.put("result", autenticado);
                    resp.put("error", autenticado ? JSONObject.NULL : "Authentication failed!");
                    w.write(resp + "\n"); w.flush();
                    if (!autenticado) { s.close(); return; }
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
                w.write(resp + "\n"); w.flush();
            }
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    private Object rpc(String m, JSONArray p) throws Exception {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        switch (m) {
            case "getAceStreamHome": return dirPublico.getAbsolutePath();
            case "getAppDir": return dirPrivado.getAbsolutePath();
            case "getDeviceId": return uuid;
            case "getDisplayLanguage": return Locale.getDefault().getDisplayLanguage();
            case "getLocale": return Locale.getDefault().toString();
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
                return f.exists() ? new JSONObject(leer(f)).optInt("version_code", 0) : 0;
            }
            case "isAndroidTv": return true;
            case "hasBrowser": return false;
            case "hasWebView": return true;
            case "unzipFile": {
                File destino = new File(p.getString(1));
                descomprimir(new FileInputStream(p.getString(0)), destino);
                hacerLegible(destino);
                return true;
            }
            default:
                // Avisos del motor (eventos, notificaciones, diálogos…): no hacen falta aquí.
                Log.d(TAG, "RPC ignorada: " + m);
                return null;
        }
    }
}
