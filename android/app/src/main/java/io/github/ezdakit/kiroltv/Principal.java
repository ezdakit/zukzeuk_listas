package io.github.ezdakit.kiroltv;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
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
 * Los enlaces acestream:// se pasan a la app de Ace Stream.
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
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings ajustes = web.getSettings();
        ajustes.setJavaScriptEnabled(true);
        ajustes.setDomStorageEnabled(true);
        // La web reconoce esta marca y se pone en modo TV aunque se pierda el ?tv=1.
        ajustes.setUserAgentString(ajustes.getUserAgentString() + " KirolEmanaldiakTV/" + BuildConfig.VERSION_NAME);

        // La web pregunta al motor de Ace Stream del aparato si cada id funciona.
        web.addJavascriptInterface(motor, "KirolMotor");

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
        web.loadUrl(BuildConfig.URL_APP);
    }

    /** Las páginas web se abren dentro; el resto (acestream://, intent://…) en su app. */
    private boolean abrirFuera(String url) {
        if (url.startsWith("http://") || url.startsWith("https://")) return false;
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
        motor.cerrar();
        web.destroy();
        super.onDestroy();
    }
}
