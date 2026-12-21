package io.github.ezdakit.kiroltv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

/**
 * Ajustes de la APK (guardados en SharedPreferences "ajustes"). La pantalla de
 * ajustes es parte de la web (botón del engranaje), que los lee y los cambia por
 * window.KirolMotor.ajustes() / cambiarAjuste(clave).
 */
final class Ajustes {

    private static final String PREFS = "ajustes";
    private static SharedPreferences prefs;
    private static Context app;

    static final int PUERTO_INTERNO = 6879;
    static final int PUERTO_EXTERNO = 6878;
    // Puerto de los demás usuarios (P2P) del motor interno; el externo usa el 8621.
    static final int PUERTO_P2P_INTERNO = 8622;

    private static final int[] COLCHONES = {0, 4, 8, 15, 30};
    private static final int[] CONEXIONES = {12, 24, 32, 64};
    private static final int[] SIN_IMAGEN = {10, 15, 20, 30, 45};

    private Ajustes() { }

    static void init(Context c) {
        if (prefs == null) {
            app = c.getApplicationContext();
            prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }
    }

    // --- Valores -------------------------------------------------------------

    /** Motor interno (Outpace dentro de la APK) o externo (AceServe / Ace Stream en el 6878). */
    static boolean motorInterno() {
        return BuildConfig.MOTOR_PROPIO && (prefs == null || prefs.getBoolean("interno", true));
    }
    static int puerto() { return motorInterno() ? PUERTO_INTERNO : PUERTO_EXTERNO; }
    static String urlMotor() { return "http://127.0.0.1:" + puerto(); }
    /** Reproductor interno (el de la app) o externo (otra app: VLC, MX Player, Ace Stream…). */
    static boolean reproductorInterno() { return prefs == null || prefs.getBoolean("repro_interno", true); }
    /** Segundos de vídeo que junta Outpace antes de darlo (su valor de fábrica es 30). */
    static int colchon() { return prefs == null ? 8 : prefs.getInt("colchon", 8); }
    /** Conexiones a la vez al buscar usuarios (Outpace trae 12). */
    static int conexiones() { return prefs == null ? 32 : prefs.getInt("conexiones", 32); }
    /** Segundos sin imagen al abrir una opción antes de pasar a la siguiente. */
    static int sinImagen() { return prefs == null ? 15 : prefs.getInt("sin_imagen", 15); }
    /** Dejar abierta la mejor opción que acaba de ir bien. */
    static boolean caliente() { return prefs == null || prefs.getBoolean("caliente", true); }

    // --- Para la web ---------------------------------------------------------

    static String json() {
        try {
            return new JSONObject()
                    .put("propio", BuildConfig.MOTOR_PROPIO)
                    .put("interno", motorInterno())
                    .put("reproInterno", reproductorInterno())
                    .put("colchon", colchon())
                    .put("conexiones", conexiones())
                    .put("caliente", caliente())
                    .put("sinImagen", sinImagen())
                    .put("puerto", puerto())
                    .put("version", BuildConfig.VERSION_NAME)
                    .put("error", MotorPropio.ultimoError == null ? "" : MotorPropio.ultimoError)
                    .toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /** Pasa el ajuste al valor siguiente y aplica el cambio (arranca, para o reinicia el motor). */
    static synchronized void cambiar(String clave) {
        if (prefs == null || clave == null) return;
        switch (clave) {
            case "interno":
                if (!BuildConfig.MOTOR_PROPIO) return;
                boolean nuevo = !motorInterno();
                prefs.edit().putBoolean("interno", nuevo).apply();
                if (nuevo) MotorPropio.arrancar(app); else MotorPropio.parar();
                break;
            case "reproInterno":
                prefs.edit().putBoolean("repro_interno", !reproductorInterno()).apply();
                break;
            case "colchon":
                siguiente("colchon", colchon(), COLCHONES);
                MotorPropio.reiniciar(app);
                break;
            case "conexiones":
                siguiente("conexiones", conexiones(), CONEXIONES);
                MotorPropio.reiniciar(app);
                break;
            case "sinImagen":
                siguiente("sin_imagen", sinImagen(), SIN_IMAGEN);
                break;
            case "caliente":
                prefs.edit().putBoolean("caliente", !caliente()).apply();
                if (!caliente()) MotorPropio.soltarCalienteYa();
                break;
            case "reiniciar":
                if (motorInterno()) MotorPropio.reiniciar(app);
                break;
            default:
        }
    }

    private static void siguiente(String clave, int actual, int[] valores) {
        int i = 0;
        while (i < valores.length && valores[i] != actual) i++;
        prefs.edit().putInt(clave, valores[(i + 1) % valores.length]).apply();
    }
}
