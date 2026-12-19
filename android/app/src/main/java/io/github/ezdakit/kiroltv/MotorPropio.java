package io.github.ezdakit.kiroltv;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.util.Map;

/**
 * Motor de Ace Stream propio (Outpace, código abierto en Rust).
 * El binario va en el APK como lib/ABI/liboutpace.so: Android lo deja en
 * nativeLibraryDir, que es el único sitio desde el que una app puede ejecutar un
 * programa. Se arranca como proceso aparte escuchando en Ajustes.PUERTO_INTERNO
 * (127.0.0.1) y se vuelve a arrancar si se cae. Su salida va a logcat (etiqueta
 * "Outpace") y a files/outpace.log, que se puede ver desde la app.
 * Solo funciona si la APK se compiló con MOTOR_PROPIO=1; si no, no hace nada.
 */
final class MotorPropio {

    private static final String TAG = "Outpace";
    private static final long REARRANQUE_MS = 3000;
    private static final long LOG_MAX = 512 * 1024;

    private static Process proceso;
    private static Thread vigilante;
    private static volatile boolean parado;
    static volatile String ultimoError;

    private MotorPropio() { }

    static boolean activo() { return Ajustes.motorInterno(); }

    static synchronized void arrancar(Context contexto) {
        Ajustes.init(contexto);
        if (!activo() || vigilante != null) return;
        final Context app = contexto.getApplicationContext();
        parado = false;
        vigilante = new Thread(new Runnable() {
            @Override public void run() { vigilar(app); }
        }, "motor-propio");
        vigilante.setDaemon(true);
        vigilante.start();
    }

    /** Para aplicar ajustes nuevos: se para y se vuelve a arrancar. */
    static void reiniciar(final Context c) {
        parar();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() { arrancar(c); }
        }, 1500);
    }

    static synchronized void soltarCalienteYa() { soltarCaliente(); }

    static synchronized void parar() {
        parado = true;
        if (vigilante != null) vigilante.interrupt();
        vigilante = null;
        soltarCaliente();
        if (calienteHilo != null) calienteHilo.interrupt();
        calienteHilo = null;
        if (proceso != null) proceso.destroy();
        proceso = null;
    }

    private static void vigilar(Context app) {
        File binario = new File(app.getApplicationInfo().nativeLibraryDir, "liboutpace.so");
        File datos = new File(app.getFilesDir(), "outpace");
        datos.mkdirs();
        File log = new File(app.getFilesDir(), "outpace.log");
        while (!parado) {
            try {
                if (!binario.exists()) {
                    ultimoError = "No está el motor en el APK (" + binario + ")";
                    escribir(log, ultimoError + "\n");
                    return;
                }
                if (log.length() > LOG_MAX) log.delete();
                ProcessBuilder pb = new ProcessBuilder(binario.getAbsolutePath(), "serve");
                pb.directory(datos);
                pb.redirectErrorStream(true);
                Map<String, String> env = pb.environment();
                env.put("HOME", datos.getAbsolutePath());
                env.put("TMPDIR", app.getCacheDir().getAbsolutePath());
                env.put("OUTPACE_DATA_DIR", datos.getAbsolutePath());
                env.put("OUTPACE_CACHE_TYPE", "memory");
                env.put("OUTPACE_BIND", "127.0.0.1:" + Ajustes.PUERTO_INTERNO);
                env.put("OUTPACE_ACE_COMPAT", "1");
                // Puerto P2P propio: el 8621 (el de siempre) lo usa AceServe / Ace Stream si
                // está encendido, y Outpace no arrancaría ("address in use").
                env.put("OUTPACE_PEER_LISTEN", "0.0.0.0:" + Ajustes.PUERTO_P2P_INTERNO);
                // Arranque más rápido: más conexiones a la vez al buscar usuarios
                // (por defecto 12) y menos colchón antes de dar vídeo (por defecto
                // 30 s con 15 s de plazo para reunirlo).
                env.put("OUTPACE_MAX_PARALLEL_CONNECT", String.valueOf(Ajustes.conexiones()));
                int colchon = Ajustes.colchon();
                env.put("OUTPACE_PREBUFFER_MS", String.valueOf(colchon * 1000));
                if (colchon > 0) env.put("OUTPACE_PREBUFFER_TIMEOUT_MS", String.valueOf(Math.max(3000, colchon * 750)));
                escribir(log, "\n=== Arrancando " + binario + " en 127.0.0.1:" + Ajustes.PUERTO_INTERNO
                        + " (colchón " + Ajustes.colchon() + " s, conexiones " + Ajustes.conexiones() + ")\n");
                Process p;
                synchronized (MotorPropio.class) {
                    if (parado) return;
                    p = pb.start();
                    proceso = p;
                }
                ultimoError = null;
                BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                for (String l; (l = r.readLine()) != null; ) {
                    Log.i(TAG, l);
                    escribir(log, l + "\n");
                }
                int codigo = p.waitFor();
                ultimoError = "El motor terminó con código " + codigo;
                escribir(log, "=== " + ultimoError + "\n");
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                ultimoError = e.getClass().getSimpleName() + ": " + e.getMessage();
                Log.e(TAG, "No se pudo arrancar el motor", e);
                escribir(log, "=== Error: " + ultimoError + "\n");
            }
            try { Thread.sleep(REARRANQUE_MS); } catch (InterruptedException e) { return; }
        }
    }

    private static synchronized void escribir(File f, String texto) {
        try (FileOutputStream o = new FileOutputStream(f, true)) {
            o.write(texto.getBytes("UTF-8"));
        } catch (Exception ignorado) { }
    }

    // --- Opción "en caliente" ------------------------------------------------
    // Una sola sesión abierta a la vez: la mejor de las que han ido hace poco. Se
    // mantiene viva leyendo su stat cada 20 s (Outpace la suelta a los 60 s sin
    // lecturas) y se cierra si en CALIENTE_MS nadie la vuelve a confirmar.
    private static final long CALIENTE_MS = 3 * 60 * 1000;
    private static final long CAMBIAR_TRAS_MS = 60 * 1000;
    private static String calienteId, calienteCmd, calienteStat;
    private static int calientePeers;
    private static long calienteDesde;
    private static Thread calienteHilo;

    /**
     * Tras una comprobación buena: ¿se queda abierta esta sesión? Si devuelve false,
     * quien llama la cierra.
     */
    /** puntos: cuanto más, mejor (nota y velocidad, ver Motor.probar). */
    static synchronized boolean dejarCaliente(String id, int puntos, String cmd, String stat) {
        if (!activo() || !Ajustes.caliente()) return false;
        long ahora = System.currentTimeMillis();
        if (id.equals(calienteId)) {           // la misma: se renueva y la nueva sobra
            calienteDesde = ahora;
            calientePeers = Math.max(calientePeers, puntos);
            return false;
        }
        boolean cambiar = calienteId == null || puntos >= calientePeers
                || ahora - calienteDesde > CAMBIAR_TRAS_MS;
        if (!cambiar) return false;
        soltarCaliente();
        calienteId = id; calienteCmd = cmd; calienteStat = stat;
        calientePeers = puntos; calienteDesde = ahora;
        if (calienteHilo == null) {
            calienteHilo = new Thread(new Runnable() {
                @Override public void run() { mantenerCaliente(); }
            }, "motor-caliente");
            calienteHilo.setDaemon(true);
            calienteHilo.start();
        }
        return true;
    }

    private static synchronized void soltarCaliente() {
        final String cmd = calienteCmd;
        calienteId = calienteCmd = calienteStat = null;
        calientePeers = 0;
        if (cmd != null) new Thread(new Runnable() {
            @Override public void run() {
                try { Motor.get(cmd + "?method=stop", 3000); } catch (Exception ignorado) { }
            }
        }).start();
    }

    private static void mantenerCaliente() {
        while (!parado) {
            try { Thread.sleep(20000); } catch (InterruptedException e) { return; }
            String stat;
            synchronized (MotorPropio.class) {
                if (calienteId != null && System.currentTimeMillis() - calienteDesde > CALIENTE_MS) soltarCaliente();
                stat = calienteStat;
            }
            if (stat != null) {
                try { Motor.get(stat, 5000); } catch (Exception ignorado) { }
            }
        }
    }

    /** Las últimas líneas del registro del motor, para verlas en la tele. */
    static String finalDelLog(Context c, int bytes) {
        File f = new File(c.getFilesDir(), "outpace.log");
        if (!f.exists()) return "(sin registro todavía)";
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long desde = Math.max(0, r.length() - bytes);
            r.seek(desde);
            byte[] b = new byte[(int) (r.length() - desde)];
            r.readFully(b);
            return new String(b, "UTF-8");
        } catch (Exception e) {
            return "No se pudo leer el registro: " + e.getMessage();
        }
    }
}
