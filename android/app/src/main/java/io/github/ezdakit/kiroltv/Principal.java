package io.github.ezdakit.kiroltv;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Abre la web de KirolEmanaldiak a pantalla completa. La dirección es fija
 * (BuildConfig.URL_APP) y no se puede cambiar desde la tele.
 * Los enlaces acestream:// se abren en el reproductor propio, con el motor de
 * Acestream que va dentro de la APK (no hace falta instalar Ace Stream).
 */
public class Principal extends Activity {

    private static final long REINTENTO_MS = 15000;
    private static final Pattern ACESTREAM = Pattern.compile("^acestream://([0-9a-fA-F]{40})");

    private WebView web;
    private boolean limpiarHistorial;
    private static final long SALIR_MS = 2000;
    private long ultimoAtras;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable reintentar = new Runnable() {
        @Override public void run() { cargarInicio(); }
    };

    @Override
    protected void onCreate(Bundle estado) {
        super.onCreate(estado);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // La VPN primero (para que el motor ya salga por ella) y luego el motor,
        // que tarda unos segundos en arrancar: se lanza ya para tenerlo listo.
        if (estado == null) prepararVpn(); else MotorServicio.arrancar(this);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings ajustes = web.getSettings();
        ajustes.setJavaScriptEnabled(true);
        ajustes.setDomStorageEnabled(true);
        // La web reconoce esta marca y se pone en modo TV aunque se pierda el ?tv=1.
        ajustes.setUserAgentString(ajustes.getUserAgentString() + " KirolEmanaldiakTV");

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

    private static final int PEDIR_VPN = 1;

    /** La primera vez Android pregunta si se permite la VPN. */
    private void prepararVpn() {
        if (!Vpn.quiere(this)) { MotorServicio.arrancar(this); return; }
        Intent permiso = VpnService.prepare(this);
        if (permiso == null) { arrancarVpnYMotor(); return; }
        try {
            startActivityForResult(permiso, PEDIR_VPN);
        } catch (Exception e) {
            MotorServicio.arrancar(this);
        }
    }

    @Override
    protected void onActivityResult(int codigo, int resultado, Intent datos) {
        super.onActivityResult(codigo, resultado, datos);
        if (codigo != PEDIR_VPN) return;
        if (resultado == RESULT_OK) arrancarVpnYMotor();
        else {
            Toast.makeText(this, "Sin VPN: los canales van por tu conexión normal", Toast.LENGTH_LONG).show();
            MotorServicio.arrancar(this);
        }
    }

    private void arrancarVpnYMotor() {
        final Context app = getApplicationContext();
        new Thread(() -> {
            Vpn.activar(app);
            MotorServicio.arrancar(app);
            handler.post(() -> Toast.makeText(app, Vpn.estado, Toast.LENGTH_LONG).show());
        }, "vpn").start();
    }

    private void cargarInicio() {
        limpiarHistorial = true;
        web.loadUrl(BuildConfig.URL_APP);
    }

    /**
     * Las páginas web se abren dentro; acestream:// en el reproductor propio; el
     * resto (intent://…) en su app.
     */
    private boolean abrirFuera(String url) {
        if (url.startsWith("http://") || url.startsWith("https://")) return false;
        Matcher m = ACESTREAM.matcher(url);
        if (m.find()) {
            startActivity(new Intent(this, Reproductor.class).putExtra(Reproductor.EXTRA_ID, m.group(1).toLowerCase()));
            return true;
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

    @Override protected void onResume() { super.onResume(); web.onResume(); }
    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override protected void onSaveInstanceState(Bundle estado) { super.onSaveInstanceState(estado); web.saveState(estado); }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(reintentar);
        web.destroy();
        // Al cerrar la app se para el motor (si no, seguiría compartiendo vídeo).
        if (isFinishing()) {
            MotorServicio.detener(this);
            new Thread(Vpn::desactivar, "vpn-fin").start();
        }
        super.onDestroy();
    }
}
