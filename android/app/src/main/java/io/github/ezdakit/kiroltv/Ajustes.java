package io.github.ezdakit.kiroltv;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Pantalla de ajustes (APK con motor propio) y los valores guardados.
 * Se maneja con el mando: cada botón cambia su valor al pulsar OK.
 */
public class Ajustes extends Activity {

    private static final String PREFS = "ajustes";
    private static SharedPreferences prefs;

    static final int PUERTO_INTERNO = 6879;
    static final int PUERTO_EXTERNO = 6878;

    private static final int[] COLCHONES = {0, 4, 8, 15, 30};
    private static final int[] CONEXIONES = {12, 24, 32, 64};

    static void init(Context c) {
        if (prefs == null) prefs = c.getApplicationContext().getSharedPreferences(PREFS, MODE_PRIVATE);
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
    /** Dejar abierta la mejor opción que acaba de ir bien. */
    static boolean caliente() { return prefs == null || prefs.getBoolean("caliente", true); }

    // --- Pantalla ------------------------------------------------------------

    private LinearLayout lista;

    @Override
    protected void onCreate(Bundle estado) {
        super.onCreate(estado);
        init(this);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.BLACK);
        lista = new LinearLayout(this);
        lista.setOrientation(LinearLayout.VERTICAL);
        lista.setPadding(80, 40, 80, 40);
        sv.addView(lista);
        setContentView(sv);
        pintar();
    }

    private void pintar() {
        lista.removeAllViews();
        titulo("Ajustes · " + BuildConfig.VERSION_NAME);
        boolean interno = motorInterno();
        final String enUso = "Motor en uso: " + (interno ? "interno (Outpace)" : "externo (AceServe / Ace Stream)")
                + " en el puerto " + puerto();
        final TextView estadoMotor = texto(enUso + " · comprobando…");
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean vivo = new Motor(null).motorVivo();
                runOnUiThread(new Runnable() {
                    @Override public void run() { estadoMotor.setText(enUso + " · " + (vivo ? "contesta" : "no contesta")); }
                });
            }
        }).start();

        boton("Motor: " + (interno ? "INTERNO (Outpace, dentro de la app)" : "EXTERNO (AceServe / Ace Stream)"), new Runnable() {
            @Override public void run() {
                boolean nuevo = !motorInterno();
                prefs.edit().putBoolean("interno", nuevo).apply();
                if (nuevo) MotorPropio.arrancar(Ajustes.this); else MotorPropio.parar();
            }
        });
        boton("Reproductor: " + (reproductorInterno() ? "INTERNO (el de la app)"
                : interno ? "EXTERNO (elegir app: VLC, MX Player…)" : "EXTERNO (app de Ace Stream / AceServe)"), new Runnable() {
            @Override public void run() { prefs.edit().putBoolean("repro_interno", !reproductorInterno()).apply(); }
        });
        if (interno) {
            boton("Colchón antes de dar vídeo: " + colchon() + " s  (menos = sale antes, más = menos cortes)", new Runnable() {
                @Override public void run() { siguiente("colchon", colchon(), COLCHONES); MotorPropio.reiniciar(Ajustes.this); }
            });
            boton("Conexiones a la vez al buscar usuarios: " + conexiones(), new Runnable() {
                @Override public void run() { siguiente("conexiones", conexiones(), CONEXIONES); MotorPropio.reiniciar(Ajustes.this); }
            });
            boton("Dejar lista la mejor opción (vídeo al momento): " + (caliente() ? "SÍ" : "NO"), new Runnable() {
                @Override public void run() {
                    prefs.edit().putBoolean("caliente", !caliente()).apply();
                    if (!caliente()) MotorPropio.soltarCalienteYa();
                }
            });
            boton("Reiniciar el motor interno", new Runnable() {
                @Override public void run() { MotorPropio.reiniciar(Ajustes.this); }
            });
            boton("Ver registro del motor", new Runnable() {
                @Override public void run() { Motor.verLogMotor(Ajustes.this); }
            });
        } else {
            boton("Abrir AceServe", new Runnable() {
                @Override public void run() { Motor.abrirAppExterna(Ajustes.this); }
            });
        }
        boton("Volver", new Runnable() { @Override public void run() { finish(); } });
        if (lista.getChildCount() > 2) lista.getChildAt(2).requestFocus();
    }

    private void siguiente(String clave, int actual, int[] valores) {
        int i = 0;
        while (i < valores.length && valores[i] != actual) i++;
        prefs.edit().putInt(clave, valores[(i + 1) % valores.length]).apply();
    }

    private void titulo(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(Color.WHITE);
        v.setTextSize(24);
        v.setPadding(0, 0, 0, 16);
        lista.addView(v);
    }

    private TextView texto(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(Color.LTGRAY);
        v.setTextSize(15);
        v.setPadding(0, 0, 0, 20);
        lista.addView(v);
        return v;
    }

    private void boton(String t, final Runnable accion) {
        final Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int pos = lista.indexOfChild(b);
                accion.run();
                if (isFinishing()) return;
                pintar();
                if (pos >= 0 && pos < lista.getChildCount()) lista.getChildAt(pos).requestFocus();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 6, 0, 6);
        lista.addView(b, lp);
    }
}
