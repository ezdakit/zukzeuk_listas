package io.github.ezdakit.kiroltv;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

/**
 * Abre la web de KirolEmanaldiak a pantalla completa. La dirección es fija
 * (BuildConfig.URL_APP) y no se puede cambiar desde la tele.
 * Los enlaces acestream:// se ven en el reproductor propio (Reproductor), que
 * pide el vídeo al motor de Ace Stream de la tele; si no hay motor, se pasan a
 * la app de Ace Stream.
 */
public class Principal extends Activity {

    private static final long REINTENTO_MS = 15000;

    private WebView web;
    private boolean limpiarHistorial;
    private static final long SALIR_MS = 2000;
    private long ultimoAtras;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Motor motor = new Motor(new Motor.Aviso() {
        @Override public void resultado(final String json) {
            handler.post(new Runnable() {
                @Override public void run() {
                    if (web != null) web.evaluateJavascript("window.resultadoMotor && resultadoMotor(" + json + ")", null);
                }
            });
        }
    });
    private final Runnable reintentar = new Runnable() {
        @Override public void run() { cargarInicio(); }
    };

    @Override
    protected void onCreate(Bundle estado) {
        super.onCreate(estado);
        // En la tele, apaisada; en el móvil, la orientación del teléfono (vertical).
        if (esTele()) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings ajustes = web.getSettings();
        ajustes.setJavaScriptEnabled(true);
        ajustes.setDomStorageEnabled(true);
        // La web reconoce esta marca y se pone en modo TV aunque se pierda el ?tv=1.
        // En el móvil la marca se queda (la web enseña la versión de la APK), pero se abre
        // con ?movil=1 para que la web salga como en el móvil y no en modo TV.
        ajustes.setUserAgentString(ajustes.getUserAgentString() + " KirolEmanaldiakTV/" + BuildConfig.VERSION_NAME);

        // APK de prueba con motor propio (Outpace): se arranca aquí y vive con la app.
        Ajustes.init(this);
        MotorPropio.arrancar(this);

        // La web pregunta al motor de Ace Stream del aparato si cada id funciona.
        motor.actividad = this;
        web.addJavascriptInterface(motor, "KirolMotor");

        // Si la VPN estaba encendida al cerrar, se vuelve a encender.
        if (Vpn.quiere(this) && !Vpn.activa && !Vpn.conectando) pedirVpn();

        web.setWebViewClient(new WebViewClient() {
            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView vista, String url) {
                return abrirFuera(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView vista, android.webkit.WebResourceRequest peticion) {
                return abrirFuera(peticion.getUrl().toString());
            }

            // Tras cargar la dirección de inicio, Atrás no debe volver al aviso de error.
            @Override
            public void onPageFinished(WebView vista, String url) {
                if (limpiarHistorial && url.startsWith("http")) {
                    limpiarHistorial = false;
                    vista.clearHistory();
                }
            }

            // Solo se llama para la página principal: sin conexión, aviso y reintento.
            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView vista, int codigo, String descripcion, String url) {
                vista.loadDataWithBaseURL(null,
                    "<html><body style='margin:0;height:100vh;display:flex;align-items:center;justify-content:center;"
                    + "background:#000;color:#a8a8a8;font:4vw sans-serif;text-align:center'>"
                    + "Sin conexión.<br>Reintentando…</body></html>",
                    "text/html", "utf-8", null);
                handler.removeCallbacks(reintentar);
                handler.postDelayed(reintentar, REINTENTO_MS);
            }
        });

        setContentView(web);
        web.requestFocus();
        if (estado == null || web.restoreState(estado) == null) cargarInicio();
    }

    private void cargarInicio() {
        limpiarHistorial = true;
        web.loadUrl(esTele() ? BuildConfig.URL_APP
            : BuildConfig.URL_APP + (BuildConfig.URL_APP.contains("?") ? "&" : "?") + "movil=1");
    }

    /** Tele (Android TV / Google TV / Fire TV) o caja sin pantalla táctil. */
    private boolean esTele() {
        UiModeManager modo = (UiModeManager) getSystemService(UI_MODE_SERVICE);
        if (modo != null && modo.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) return true;
        PackageManager pm = getPackageManager();
        return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
            || !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
    }

    /** Las páginas web se abren dentro; el resto (acestream://, intent://…) en su app. */
    private boolean abrirFuera(String url) {
        if (url.startsWith("http://") || url.startsWith("https://")) return false;
        if (url.startsWith("acestream:")) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("([0-9a-fA-F]{40})").matcher(url);
            if (m.find()) {
                String id = m.group(1).toLowerCase();
                if (Ajustes.reproductorInterno()) { abrirReproductor(id); return true; }
                if (Ajustes.motorInterno()) {
                    // Reproductor externo con el motor interno: se le pasa el vídeo por HTTP.
                    try {
                        Intent v = new Intent(Intent.ACTION_VIEW);
                        v.setDataAndType(Uri.parse(Ajustes.urlMotor() + "/ace/getstream?id=" + id), "video/*");
                        startActivity(Intent.createChooser(v, "Ver con…"));
                    } catch (Exception e) {
                        Toast.makeText(this, "No hay ningún reproductor de vídeo instalado", Toast.LENGTH_LONG).show();
                    }
                    return true;
                }
                // Reproductor externo con motor externo: el acestream:// va a su app, como antes.
            }
        }
        try {
            Intent intent = url.startsWith("intent:")
                ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, url.startsWith("acestream:")
                ? "Instala Ace Stream para ver este canal" : "No hay ninguna app para abrir este enlace",
                Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo abrir el enlace", Toast.LENGTH_LONG).show();
        }
        return true;
    }

    // Lee de la web las opciones del canal abierto (en el orden de la lista: las que
    // van mejor arriba) para que el reproductor pueda pasar a otra si una se corta.
    private static final String LEER_OPCIONES = "(function(){"
        + "var t=document.getElementById('hoja-titulo');"
        + "var o=[].map.call(document.querySelectorAll('#opciones a[data-id]'),function(a){"
        + "var s=a.querySelector('span'),p=a.querySelector('.disp.ok');"
        + "return {id:a.getAttribute('data-id'),n:(s||a).textContent,mal:a.classList.contains('falla'),ko:!!a.querySelector('.disp.ko'),p:p?parseInt(p.getAttribute('data-puntos')||p.textContent,10)||0:0};});"
        + "return JSON.stringify({t:t?t.textContent:'',o:o});})()";

    private void abrirReproductor(final String id) {
        motor.cancelar();
        web.evaluateJavascript(LEER_OPCIONES, new android.webkit.ValueCallback<String>() {
            @Override public void onReceiveValue(String valor) {
                java.util.ArrayList<String> ids = new java.util.ArrayList<>(), nombres = new java.util.ArrayList<>();
                java.util.ArrayList<String> idsMal = new java.util.ArrayList<>(), nombresMal = new java.util.ArrayList<>();
                java.util.ArrayList<Integer> peers = new java.util.ArrayList<>(), peersMal = new java.util.ArrayList<>();
                int peersElegida = 0;
                String titulo = "", nombre = id.substring(0, 8);
                try {
                    org.json.JSONObject d = new org.json.JSONObject(new org.json.JSONArray("[" + valor + "]").getString(0));
                    titulo = d.optString("t");
                    org.json.JSONArray o = d.optJSONArray("o");
                    for (int i = 0; o != null && i < o.length(); i++) {
                        org.json.JSONObject x = o.getJSONObject(i);
                        String xid = x.optString("id"), xn = x.optString("n").trim();
                        if (xid.equals(id)) { nombre = xn; peersElegida = x.optInt("p"); continue; }
                        if (!xid.matches("[0-9a-f]{40}") || ids.contains(xid) || idsMal.contains(xid)) continue;
                        // -1: marcada KO a mano (el reproductor no la prueba ni salta a ella).
                        if (x.optBoolean("mal")) { idsMal.add(xid); nombresMal.add(xn); peersMal.add(x.optBoolean("ko") ? -1 : 0); }
                        else { ids.add(xid); nombres.add(xn); peers.add(x.optInt("p")); }
                    }
                } catch (Exception ignorado) { }
                // La elegida primero, luego las demás y al final las que no arrancaban.
                ids.add(0, id); nombres.add(0, nombre); peers.add(0, peersElegida);
                ids.addAll(idsMal); nombres.addAll(nombresMal); peers.addAll(peersMal);
                int[] listaPeers = new int[peers.size()];
                for (int k = 0; k < listaPeers.length; k++) listaPeers[k] = peers.get(k);
                Intent i = new Intent();
                i.setClassName(getPackageName(), "io.github.ezdakit.kiroltv.Reproductor");
                i.putExtra("titulo", titulo);
                i.putExtra("ids", ids.toArray(new String[0]));
                i.putExtra("nombres", nombres.toArray(new String[0]));
                i.putExtra("peers", listaPeers);
                try { startActivity(i); } catch (Exception e) {
                    Toast.makeText(Principal.this, "No se pudo abrir el reproductor", Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    /**
     * Atrás del mando: vuelve un paso en la web. En la primera pantalla avisa y,
     * si se pulsa otra vez en 2 segundos, cierra la app.
     */
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web.canGoBack()) { web.goBack(); return; }
        long ahora = System.currentTimeMillis();
        if (ahora - ultimoAtras < SALIR_MS) { finish(); return; }
        ultimoAtras = ahora;
        Toast.makeText(this, "Pulsa Atrás otra vez para salir", Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ VPN

    private static final int PEDIR_VPN = 1;

    /** Botón VPN: apaga si estaba encendida (o encendiéndose) y enciende si no. */
    void cambiarVpn() {
        if (Vpn.quiere(this)) {
            Vpn.guardar(this, false);
            new Thread(new Runnable() {
                @Override public void run() { Vpn.desactivar(); avisarVpn(); }
            }, "vpn-fin").start();
            Toast.makeText(this, "VPN apagada", Toast.LENGTH_SHORT).show();
        } else {
            Vpn.guardar(this, true);
            pedirVpn();
        }
        avisarVpn();
    }

    /** La primera vez Android pregunta si se permite la VPN. */
    private void pedirVpn() {
        Intent permiso;
        try { permiso = android.net.VpnService.prepare(this); } catch (Exception e) { permiso = null; }
        if (permiso == null) { arrancarVpn(); return; }
        try {
            startActivityForResult(permiso, PEDIR_VPN);
        } catch (ActivityNotFoundException e) {
            Vpn.guardar(this, false);
            Toast.makeText(this, "Esta tele no permite VPN en apps", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int codigo, int resultado, Intent datos) {
        super.onActivityResult(codigo, resultado, datos);
        if (codigo != PEDIR_VPN) return;
        if (resultado == RESULT_OK) arrancarVpn();
        else {
            Vpn.guardar(this, false);
            Toast.makeText(this, "Sin permiso para la VPN", Toast.LENGTH_LONG).show();
            avisarVpn();
        }
    }

    private void arrancarVpn() {
        Vpn.conectando = true;
        avisarVpn();
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                Vpn.activar(app);
                // Si se apagó mientras conectaba, se quita.
                if (!Vpn.quiere(app)) Vpn.desactivar();
                handler.post(new Runnable() {
                    @Override public void run() { Toast.makeText(app, Vpn.estado, Toast.LENGTH_LONG).show(); }
                });
                avisarVpn();
            }
        }, "vpn").start();
    }

    /** Repinta el botón VPN de la web. */
    private void avisarVpn() {
        handler.post(new Runnable() {
            @Override public void run() {
                if (web != null) web.evaluateJavascript("window.alCambiarVpn && alCambiarVpn()", null);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        // Avisa a la web de que se ha vuelto (p. ej. de AceServe tras reiniciar el motor).
        web.evaluateJavascript("window.alVolverApp && alVolverApp()", null);
        // Lo que probó el reproductor mientras se veía el canal pasa a la lista.
        synchronized (Motor.paraLaLista) {
            for (String json : Motor.paraLaLista)
                web.evaluateJavascript("window.resultadoMotor && resultadoMotor(" + json + ")", null);
            Motor.paraLaLista.clear();
        }
    }
    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override protected void onSaveInstanceState(Bundle estado) { super.onSaveInstanceState(estado); web.saveState(estado); }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(reintentar);
        motor.cerrar();
        if (isFinishing()) MotorPropio.parar();
        web.destroy();
        super.onDestroy();
    }
}
