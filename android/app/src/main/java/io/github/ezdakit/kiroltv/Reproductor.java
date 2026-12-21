package io.github.ezdakit.kiroltv;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import org.json.JSONObject;

import java.util.ArrayList;

/**
 * Reproduce un canal pidiendo el vídeo al motor de Ace Stream de la tele
 * (http://127.0.0.1:6878, p. ej. AceServe) en vez de abrir la app de Ace Stream.
 * Recibe las opciones del canal (extras "ids", "nombres" y "peers", la elegida
 * primero) y, si una se corta o no arranca, pasa sola a la siguiente. Si no hay
 * motor que conteste, abre el canal en la app de Ace Stream.
 *
 * Mando: OK enseña u oculta la información; izquierda/derecha cambian de opción;
 * arriba va a la opción con más peers; abajo abre la opción en la app de Ace
 * Stream; Atrás vuelve a la lista.
 */
public class Reproductor extends Activity {

    private static final long PARADO_MS = 20_000;       // cargando tras haber tenido imagen

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout raiz;
    private SurfaceView superficie;
    private TextView esquina, centro;
    // Panel de detalles (OK): título, opción, cuatro datos y ayuda de teclas.
    private LinearLayout panel;
    private TextView panelTitulo, panelSub, panelExtra;
    private final TextView[] datos = new TextView[4];

    private String titulo;
    private String[] ids, nombres;
    private int[] peersOpcion;      // puntos de cada opción: nota*10000 + KB/s (ver puntos()); -1 = KO
    private boolean[] fallida;      // opciones que han fallado en esta sesión
    // Pruebas de las demás opciones mientras se ve una (de 1 en 1, con pausas, y solo
    // si el vídeo tiene colchón): así ↑ lleva de verdad a la mejor.
    private static final long PAUSA_PRUEBAS_MS = 10_000;
    private static final long COLCHON_MIN_MS = 3_000;
    private Motor sondeo;
    private long[] probadaEn;
    private boolean probando;
    private long finPrueba;
    private String ultimaPrueba = "";
    private boolean resultadoDado;
    private long viendoDesde;       // desde cuándo hay imagen sin parar (0 = no hay)
    private int actual;
    private int fallosSeguidos;     // opciones seguidas que han fallado sin intervención
    private boolean reintentado;    // ya se reintentó una vez la opción actual
    // La opción actual ha llegado a verse: si se corta, se reconecta a ella sin parar
    // hasta que el usuario cambie con las flechas o salga (Ramón lo pidió).
    private boolean seQuedaEnEsta;
    private boolean parado;         // se ha dado la vuelta a todas: se espera al mando
    // Información en pantalla: 0 nada, 1 recuadro pequeño arriba a la derecha, 2 además el detalle completo.
    // OK sube un paso (y desde el detalle vuelve a nada); Atrás baja un paso.
    private int nivelInfo = 0;

    private ExoPlayer player;
    private volatile int sesion;
    private volatile boolean cerrando;
    private volatile String urlStat, urlComando;
    private String urlVideo;
    private long desde;             // cuándo empezó a esperar imagen
    private boolean huboImagen;
    private long inicioOpcion;

    // Lo último que dijo el motor.
    private volatile int peers, vel, velSubida;
    private volatile long descargado;
    private volatile String estadoMotor = "";
    private volatile String fase = "";
    private final ArrayList<String> historial = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        titulo = getIntent().getStringExtra("titulo");
        ids = getIntent().getStringArrayExtra("ids");
        nombres = getIntent().getStringArrayExtra("nombres");
        if (titulo == null) titulo = "";
        if (ids == null) ids = new String[0];
        if (nombres == null || nombres.length != ids.length) nombres = ids.clone();
        peersOpcion = getIntent().getIntArrayExtra("peers");
        if (peersOpcion == null || peersOpcion.length != ids.length) peersOpcion = new int[ids.length];
        fallida = new boolean[ids.length];
        probadaEn = new long[ids.length];
        sondeo = new Motor(new Motor.Aviso() {
            @Override public void resultado(final String json) {
                handler.post(new Runnable() { @Override public void run() { resultadoPrueba(json); } });
            }
        }, false);

        raiz = new FrameLayout(this);
        raiz.setBackgroundColor(Color.BLACK);
        superficie = new SurfaceView(this);
        raiz.addView(superficie, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        centro = texto(24);
        centro.setGravity(Gravity.CENTER);
        raiz.addView(centro, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        esquina = texto(15);
        esquina.setBackground(fondo(0xB817171B, 10));
        esquina.setShadowLayer(0, 0, 0, 0);
        esquina.setPadding(dp(14), dp(6), dp(14), dp(6));
        FrameLayout.LayoutParams pe = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        pe.setMargins(0, dp(24), dp(32), 0);
        raiz.addView(esquina, pe);

        panel = crearPanel();
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        pp.setMargins(dp(32), 0, dp(32), dp(24));
        raiz.addView(panel, pp);
        panel.setVisibility(View.GONE);

        setContentView(raiz);
        Motor.ocupado = true;

        if (ids.length == 0) { centro.setText("Canal no válido"); return; }
        abrir(0);
        new Thread(new Runnable() { @Override public void run() { leerEstado(); } }, "estado").start();
        handler.post(vigilar);
    }

    private TextView texto(int sp) {
        TextView t = new TextView(this);
        t.setTextColor(0xFFEEEEEE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setShadowLayer(4, 0, 0, Color.BLACK);
        return t;
    }

    private GradientDrawable fondo(int color, int radio) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radio));
        return g;
    }

    // Colores de la web (styles.css): tarjeta, línea, texto y texto suave.
    private static final int TARJETA = 0xB817171B, CAJA = 0x99303038, TEXTO = 0xFFF4F4F5, SUAVE = 0xFFA1A1AA;

    private TextView rotulo(int sp, int color, boolean negrita) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (negrita) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout crearPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setBackground(fondo(TARJETA, 18));
        p.setPadding(dp(18), dp(12), dp(18), dp(12));

        panelTitulo = rotulo(17, TEXTO, true);
        p.addView(panelTitulo);
        panelSub = rotulo(13, SUAVE, false);
        panelSub.setPadding(0, 0, 0, dp(8));
        p.addView(panelSub);

        LinearLayout fila = new LinearLayout(this);
        fila.setOrientation(LinearLayout.HORIZONTAL);
        String[] nombres = {"Usuarios", "Bajada", "Retraso sobre el directo", "Motor"};
        for (int i = 0; i < 4; i++) {
            LinearLayout caja = new LinearLayout(this);
            caja.setOrientation(LinearLayout.VERTICAL);
            caja.setBackground(fondo(CAJA, 12));
            caja.setPadding(dp(12), dp(6), dp(12), dp(6));
            TextView n = rotulo(12, SUAVE, false);
            n.setText(nombres[i]);
            caja.addView(n);
            datos[i] = rotulo(15, TEXTO, true);
            datos[i].setSingleLine(true);
            datos[i].setEllipsize(android.text.TextUtils.TruncateAt.END);
            caja.addView(datos[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.setMargins(dp(8), 0, 0, 0);
            fila.addView(caja, lp);
        }
        p.addView(fila);

        panelExtra = rotulo(12, SUAVE, false);
        panelExtra.setPadding(0, dp(6), 0, 0);
        p.addView(panelExtra);

        LinearLayout ayuda = new LinearLayout(this);
        ayuda.setOrientation(LinearLayout.HORIZONTAL);
        ayuda.setPadding(0, dp(8), 0, 0);
        String[][] teclas = {{"OK", "Ocultar"}, {"Atrás", "Menos info"}, {"OK largo", "Ir al directo"},
                {"← →", "Otra opción"}, {"↑", "La de más usuarios"}, {"↓", "Abrir fuera"}};
        for (String[] k : teclas) {
            TextView tecla = rotulo(12, TEXTO, true);
            tecla.setText(k[0]);
            tecla.setBackground(fondo(CAJA, 6));
            tecla.setPadding(dp(8), dp(2), dp(8), dp(2));
            ayuda.addView(tecla);
            TextView que = rotulo(12, SUAVE, false);
            que.setText(k[1]);
            que.setPadding(dp(6), dp(2), dp(18), dp(2));
            ayuda.addView(que);
        }
        p.addView(ayuda);
        return p;
    }

    /** 4100 KB/s → "4,1 MB/s"; 850 → "850 KB/s". */
    private static String velocidad(int kb) {
        if (kb < 1000) return kb + " KB/s";
        return String.format(java.util.Locale.forLanguageTag("es-ES"), "%.1f MB/s", kb / 1024f);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ------------------------------------------------------------------ opciones

    /** Abre la opción i: para la anterior, pide la sesión al motor y arranca el vídeo. */
    private void abrir(int i) {
        actual = ((i % ids.length) + ids.length) % ids.length;
        final int mia = ++sesion;
        reintentado = false;
        huboImagen = false;
        viendoDesde = 0;
        parado = false;
        desde = inicioOpcion = System.currentTimeMillis();
        peers = vel = velSubida = 0;
        descargado = 0;
        estadoMotor = "";
        soltarReproductor();
        pararSesion();
        cortarPrueba();
        fase = "Buscando el canal en el motor…";
        centro.setText(nombres[actual] + "\n" + fase);
        final String id = ids[actual];
        final boolean esperar = relanzando;
        relanzando = false;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    // Al reabrir la misma opción, que al motor le dé tiempo a cerrar la
                    // sesión anterior y empiece una nueva desde el directo.
                    if (esperar) Thread.sleep(1500);
                    if (mia != sesion) return;
                    JSONObject r = new JSONObject(Motor.get(Ajustes.urlMotor() + "/ace/getstream?id=" + id
                            + "&format=json&pid=kirolrep" + mia, 30_000));
                    if (mia != sesion) {
                        pararComando(r.optJSONObject("response") != null ? r.optJSONObject("response").optString("command_url", null) : null);
                        return;
                    }
                    if (!r.isNull("error")) { fallarEnHilo(mia, "motor: " + r.opt("error")); return; }
                    JSONObject s = r.getJSONObject("response");
                    urlStat = s.optString("stat_url", null);
                    urlComando = s.optString("command_url", null);
                    final String video = s.getString("playback_url");
                    handler.post(new Runnable() {
                        @Override public void run() {
                            if (mia != sesion || cerrando) return;
                            urlVideo = video;
                            fase = "Conectando con las fuentes…";
                            reproducir();
                        }
                    });
                } catch (java.net.ConnectException e) {
                    // Sin motor que conteste: se abre en la app de Ace Stream, como antes.
                    handler.post(new Runnable() {
                        @Override public void run() { if (mia == sesion && !cerrando) abrirEnAceStream(); }
                    });
                } catch (Exception e) {
                    fallarEnHilo(mia, e.getClass().getSimpleName() + ": " + e.getMessage());
                }
            }
        }, "sesion").start();
    }

    private void fallarEnHilo(final int mia, final String motivo) {
        handler.post(new Runnable() {
            @Override public void run() { if (mia == sesion && !cerrando) fallar(motivo); }
        });
    }

    /**
     * La opción actual no va. Si ya se había visto, se reconecta a ella sin parar; si
     * nunca dio imagen, a la siguiente.
     */
    private void fallar(String motivo) {
        if (parado) return;
        anotar(nombres[actual] + ": " + motivo);
        if (seQuedaEnEsta) {
            anotar(nombres[actual] + ": reconectando…");
            relanzando = true;
            abrir(actual);
            fase = "Se ha cortado. Reconectando…";
            centro.setText(nombres[actual] + "\n" + fase);
            return;
        }
        if (!fallida[actual]) Motor.paraLaLista.add(jsonResultado(ids[actual], "mal", 0, 0));
        fallida[actual] = true;
        peersOpcion[actual] = 0;
        if (huboImagen && !reintentado && urlVideo != null) {
            reintentado = true;
            huboImagen = false;
            desde = System.currentTimeMillis();
            fase = "Se ha cortado. Reintentando…";
            reproducir();
            return;
        }
        fallosSeguidos++;
        if (fallosSeguidos >= ids.length) {
            parado = true;
            soltarReproductor();
            pararSesion();
            sesion++;
            fase = "";
            centro.setText("Ninguna opción funciona ahora mismo.\n\n"
                    + "Izquierda/derecha: probar otra · Atrás: volver");
            pintar();
            return;
        }
        int siguiente = (actual + 1) % ids.length;
        anotar("→ cambio automático a " + nombres[siguiente]);
        abrir(siguiente);
    }

    private void anotar(String linea) {
        historial.add(linea);
        while (historial.size() > 6) historial.remove(0);
    }

    // ------------------------------------------------------------------ vídeo

    private void reproducir() {
        if (cerrando || urlVideo == null) return;
        soltarReproductor();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(30_000)
                .setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(true);
        player = new ExoPlayer.Builder(this)
                .setLoadControl(new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(15_000, 50_000, 2_500, 8_000).build())
                .build();
        player.setVideoSurfaceView(superficie);
        final ExoPlayer este = player;
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int st) {
                if (este != player) return;
                if (st == Player.STATE_READY) {
                    if (!huboImagen) anotar(nombres[actual] + ": imagen en "
                            + (System.currentTimeMillis() - inicioOpcion) / 1000 + " s");
                    huboImagen = true;
                    seQuedaEnEsta = true;
                    fallida[actual] = false;
                    fallosSeguidos = 0;
                    fase = "";
                    centro.setText(null);
                } else if (st == Player.STATE_BUFFERING) {
                    desde = System.currentTimeMillis();
                    cortarPrueba();
                    fase = huboImagen ? "Cargando…" : fase;
                } else if (st == Player.STATE_ENDED) {
                    fallarLuego(este, "el vídeo se ha terminado");
                }
                pintar();
            }
            @Override public void onPlayerError(PlaybackException e) {
                if (este != player) return;
                fallarLuego(este, "error de vídeo " + e.getErrorCodeName());
            }
            @Override public void onVideoSizeChanged(VideoSize v) { ajustar(v); }
        });
        MediaItem item = new MediaItem.Builder()
                .setUri(Uri.parse(urlVideo))
                .setMimeType(MimeTypes.VIDEO_MP2T)
                .build();
        player.setMediaSource(new ProgressiveMediaSource.Factory(http).createMediaSource(item));
        player.setPlayWhenReady(true);
        player.prepare();
    }

    // Fuera de la llamada del propio reproductor, que se va a soltar.
    private void fallarLuego(final ExoPlayer este, final String motivo) {
        handler.post(new Runnable() {
            @Override public void run() { if (este == player && !cerrando) fallar(motivo); }
        });
    }

    private void soltarReproductor() {
        if (player != null) { ExoPlayer p = player; player = null; p.release(); }
    }

    /** Mantiene la proporción del vídeo dentro de la pantalla. */
    private void ajustar(VideoSize v) {
        if (v.width == 0 || v.height == 0) return;
        float ratio = v.width * v.pixelWidthHeightRatio / v.height;
        int w = raiz.getWidth(), h = raiz.getHeight();
        if (w == 0 || h == 0) return;
        int vw = w, vh = Math.round(w / ratio);
        if (vh > h) { vh = h; vw = Math.round(h * ratio); }
        superficie.setLayoutParams(new FrameLayout.LayoutParams(vw, vh, Gravity.CENTER));
    }

    // ------------------------------------------------------------------ vigilancia

    /** Cada segundo: si lleva demasiado sin imagen, pasa a la siguiente opción. */
    private final Runnable vigilar = new Runnable() {
        @Override public void run() {
            if (cerrando) return;
            if (!parado) {
                boolean viendo = player != null && player.getPlaybackState() == Player.STATE_READY;
                // Un corte (iba con imagen al menos 3 s y deja de ir) baja la nota de esta opción.
                long ahora = System.currentTimeMillis();
                if (viendo) { if (viendoDesde == 0) viendoDesde = ahora; }
                else {
                    if (viendoDesde > 0 && ahora - viendoDesde >= 3000 && ids.length > 0)
                        Motor.paraLaLista.add(Motor.json(ids[actual], "corte", 0, 0, 0, null));
                    viendoDesde = 0;
                }
                long espera = System.currentTimeMillis() - desde;
                if (!viendo) {
                    // De abrir la opción a ver imagen: lo que diga Ajustes (15 s de fábrica).
                    long limite = huboImagen ? PARADO_MS : Ajustes.sinImagen() * 1000L;
                    if (espera > limite) fallar(huboImagen ? "parado " + limite / 1000 + " s sin imagen"
                            : "sin imagen en " + limite / 1000 + " s");
                    else if (!huboImagen && fase.length() > 0)
                        centro.setText(nombres[actual] + "\n" + fase + "\n" + peers + " peers · " + vel + " KB/s · "
                                + (limite - espera) / 1000 + " s");
                }
            }
            tocaProbar();
            pintar();
            handler.postDelayed(this, 1000);
        }
    };

    /**
     * Pulsación larga de OK: ir al directo. Con los cortes el reproductor va quedándose
     * atrás. Volver a pedir el mismo vídeo no sirve (el motor lo manda a medias y el
     * reproductor no lo entiende), así que se cierra la sesión en el motor y se reabre
     * la misma opción desde cero, como al cambiar de opción.
     */
    private boolean relanzando;

    private void irAlDirecto() {
        if (player == null || urlVideo == null || !huboImagen) { avisar("Todavía no hay imagen"); return; }
        long retraso = Math.max(0, player.getBufferedPosition() - player.getCurrentPosition());
        anotar(nombres[actual] + ": al directo (iba " + retraso / 1000 + " s atrás)");
        avisar("Al directo…");
        fallosSeguidos = 0;
        relanzando = true;
        abrir(actual);
    }

    /** Lanza la prueba de otra opción si toca: imagen estable, colchón suficiente y pausa cumplida. */
    private void tocaProbar() {
        if (probando || parado || !huboImagen || player == null || ids.length < 2) return;
        if (player.getPlaybackState() != Player.STATE_READY) return;
        if (player.getBufferedPosition() - player.getCurrentPosition() < COLCHON_MIN_MS) return;
        if (System.currentTimeMillis() - finPrueba < PAUSA_PRUEBAS_MS) return;
        int k = -1;
        for (int i = 0; i < ids.length; i++) {
            if (i == actual || peersOpcion[i] < 0) continue; // la que se ve y las KO, no
            if (k < 0 || probadaEn[i] < probadaEn[k]) k = i;
        }
        if (k < 0) return;
        probando = true;
        sondeo.comprobar(ids[k]);
    }

    private void cortarPrueba() {
        if (probando) sondeo.cancelar();
    }

    private void resultadoPrueba(String json) {
        if (cerrando) return;
        probando = false;
        finPrueba = System.currentTimeMillis();
        try {
            JSONObject r = new JSONObject(json);
            String estado = r.optString("estado");
            int k = java.util.Arrays.asList(ids).indexOf(r.optString("id"));
            if (k < 0 || "cancelado".equals(estado) || "sin-motor".equals(estado)) return;
            probadaEn[k] = finPrueba;
            boolean ok = "ok".equals(estado);
            if (k != actual) {
                peersOpcion[k] = ok ? puntos(r.optInt("nota", Motor.nota(r.optInt("vel"), 0)), r.optInt("vel")) : 0;
                if (ok) fallida[k] = false;
            }
            ultimaPrueba = nombres[k] + ": " + (ok ? r.optInt("nota") + "/5 · " + velocidad(r.optInt("vel")) : "no va");
            Motor.paraLaLista.add(json);
        } catch (Exception ignorado) { }
    }

    private static String jsonResultado(String id, String estado, int peers, int vel) {
        return Motor.json(id, estado, peers, vel, "ok".equals(estado) ? Motor.nota(vel, 0) : 0, null);
    }

    /** Para ordenar opciones: primero la nota y, con la misma nota, la velocidad. */
    static int puntos(int nota, int kbs) { return nota * 10000 + Math.min(Math.max(kbs, 0), 9999); }

    /** Pregunta al motor cada 2 s por los peers y la velocidad de la opción abierta. */
    private void leerEstado() {
        while (!cerrando) {
            try {
                String stat = urlStat;
                int mia = sesion;
                if (stat != null) {
                    JSONObject r = new JSONObject(Motor.get(stat, 5000));
                    JSONObject s = r.optJSONObject("response");
                    if (s != null && mia == sesion) {
                        peers = s.optInt("peers");
                        vel = s.optInt("speed_down");
                        velSubida = s.optInt("speed_up");
                        descargado = s.optLong("downloaded");
                        estadoMotor = s.optString("status");
                        int a = actual;
                        if (a < peersOpcion.length && vel > 0) peersOpcion[a] = puntos(Motor.nota(vel, 0), vel);
                    } else if (!r.isNull("error") && mia == sesion) {
                        estadoMotor = "error: " + r.opt("error");
                    }
                }
            } catch (Exception ignorado) { }
            try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
        }
    }

    private void pintar() {
        if (ids.length == 0) return;
        String codigo = nombres[actual];
        esquina.setText("● " + codigo + " · " + peers + " usuarios · " + velocidad(vel));
        // Por defecto la pantalla va limpia; OK enseña la información.
        esquina.setVisibility(nivelInfo >= 1 ? View.VISIBLE : View.GONE);
        if (nivelInfo < 2) { panel.setVisibility(View.GONE); return; }
        panel.setVisibility(View.VISIBLE);
        panelTitulo.setText(titulo.length() > 0 ? titulo : codigo);
        panelSub.setText("Opción " + (actual + 1) + " de " + ids.length + " · " + codigo
                + " · motor " + (Ajustes.motorInterno() ? "interno" : "externo"));
        datos[0].setText(String.valueOf(peers));
        datos[1].setText(velocidad(vel) + " · ↑ " + velocidad(velSubida));
        String retraso = "…";
        if (player != null && huboImagen) {
            long colchon = Math.max(0, player.getBufferedPosition() - player.getCurrentPosition()) / 1000;
            retraso = colchon + " s";
        }
        datos[2].setText(retraso);
        datos[3].setText((estadoMotor.length() > 0 ? estadoMotor : "…") + " · " + descargado / (1024 * 1024) + " MB");
        StringBuilder t = new StringBuilder();
        for (String h : historial) { if (t.length() > 0) t.append('\n'); t.append("· ").append(h); }
        if (ultimaPrueba.length() > 0) { if (t.length() > 0) t.append('\n'); t.append("Última prueba: ").append(ultimaPrueba); }
        panelExtra.setText(t.toString());
        panelExtra.setVisibility(t.length() > 0 ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------------ mando

    @Override
    public boolean onKeyDown(int codigo, KeyEvent ev) {
        switch (codigo) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                // Corta o larga se decide al soltar / en onKeyLongPress.
                if (ev.getRepeatCount() == 0) { okLargo = false; ev.startTracking(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                cambiarAMano(actual + 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                irALaMejor();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                abrirEnAceStream();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                cambiarAMano(actual - 1);
                return true;
            default:
                return super.onKeyDown(codigo, ev);
        }
    }

    private boolean okLargo;

    private static boolean esOK(int codigo) {
        return codigo == KeyEvent.KEYCODE_DPAD_CENTER || codigo == KeyEvent.KEYCODE_ENTER
                || codigo == KeyEvent.KEYCODE_NUMPAD_ENTER || codigo == KeyEvent.KEYCODE_BUTTON_A;
    }

    @Override
    public boolean onKeyLongPress(int codigo, KeyEvent ev) {
        if (esOK(codigo)) { okLargo = true; irAlDirecto(); return true; }
        return super.onKeyLongPress(codigo, ev);
    }

    @Override
    public boolean onKeyUp(int codigo, KeyEvent ev) {
        if (esOK(codigo)) {
            if (!okLargo && !ev.isCanceled()) { nivelInfo = (nivelInfo + 1) % 3; pintar(); }
            okLargo = false;
            return true;
        }
        return super.onKeyUp(codigo, ev);
    }

    /** Con información en pantalla, Atrás la quita paso a paso (no cierra el reproductor). */
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (nivelInfo > 0) { nivelInfo--; pintar(); return; }
        super.onBackPressed();
    }

    /** La opción con mejor nota y velocidad (sin contar la actual ni las que han fallado). */
    private void irALaMejor() {
        int mejor = -1;
        for (int k = 0; k < ids.length; k++) {
            if (k == actual || fallida[k] || peersOpcion[k] < 0) continue;
            if (mejor < 0 || peersOpcion[k] > peersOpcion[mejor]) mejor = k;
        }
        if (mejor < 0) { avisar("No hay otra opción disponible"); return; }
        int pm = peersOpcion[mejor];
        avisar("Cambiando a " + nombres[mejor] + (pm >= 10000 ? " (" + (pm / 10000) + "/5 · " + velocidad(pm % 10000) + ")" : ""));
        cambiarAMano(mejor);
    }

    private void avisar(String texto) {
        android.widget.Toast.makeText(this, texto, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** Abre la opción actual en la app de Ace Stream y cierra el reproductor. */
    private void abrirEnAceStream() {
        if (ids.length == 0) return;
        String id = ids[actual];
        soltarReproductor();
        pararSesion();
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("acestream://" + id));
            i.addCategory(android.content.Intent.CATEGORY_BROWSABLE);
            startActivity(i);
        } catch (Exception e) {
            avisar("Instala Ace Stream para ver este canal");
        }
        finish();
    }

    private void cambiarAMano(int i) {
        if (ids.length == 0) return;
        fallosSeguidos = 0;
        seQuedaEnEsta = false;
        int n = ((i % ids.length) + ids.length) % ids.length;
        anotar("cambio a mano a " + nombres[n]);
        abrir(n);
    }

    // ------------------------------------------------------------------ cierre

    private void pararSesion() {
        String cmd = urlComando;
        urlStat = urlComando = null;
        urlVideo = null;
        pararComando(cmd);
    }

    private static void pararComando(final String cmd) {
        if (cmd == null) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try { Motor.get(cmd + "?method=stop", 5000); } catch (Exception ignorado) { }
            }
        }, "parar").start();
    }

    // Al salir, lo visto de la opción actual también pasa a la lista (antes de que la
    // lista vuelva a primer plano y recoja los resultados).
    @Override
    protected void onPause() {
        super.onPause();
        if (!resultadoDado && huboImagen && ids.length > 0) {
            resultadoDado = true;
            Motor.paraLaLista.add(jsonResultado(ids[actual], peers > 0 ? "ok" : "mal", peers, vel));
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Al salir (Atrás o Inicio) se cierra el canal.
        finish();
    }

    @Override
    protected void onDestroy() {
        cerrando = true;
        sesion++;
        handler.removeCallbacksAndMessages(null);
        soltarReproductor();
        pararSesion();
        if (sondeo != null) sondeo.cerrar();
        Motor.ocupado = false;
        super.onDestroy();
    }
}
