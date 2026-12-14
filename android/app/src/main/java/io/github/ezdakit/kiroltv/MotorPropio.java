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
 * Motor de Ace Stream propio (APK de prueba con Outpace, código abierto en Rust).
 * El binario va en el APK como lib/ABI/liboutpace.so: Android lo deja en
 * nativeLibraryDir, que es el único sitio desde el que una app puede ejecutar un
 * programa. Se arranca como proceso aparte escuchando en BuildConfig.MOTOR_PUERTO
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

    static boolean activo() { return BuildConfig.MOTOR_PROPIO; }

    static synchronized void arrancar(Context contexto) {
        if (!activo() || vigilante != null) return;
        final Context app = contexto.getApplicationContext();
        parado = false;
        vigilante = new Thread(new Runnable() {
            @Override public void run() { vigilar(app); }
        }, "motor-propio");
        vigilante.setDaemon(true);
        vigilante.start();
    }

    static synchronized void parar() {
        parado = true;
        if (vigilante != null) vigilante.interrupt();
        vigilante = null;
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
                env.put("OUTPACE_BIND", "127.0.0.1:" + BuildConfig.MOTOR_PUERTO);
                env.put("OUTPACE_ACE_COMPAT", "1");
                escribir(log, "\n=== Arrancando " + binario + " en 127.0.0.1:" + BuildConfig.MOTOR_PUERTO + "\n");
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
