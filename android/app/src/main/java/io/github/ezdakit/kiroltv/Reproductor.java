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

    private static final String MOTOR = "http://127.0.0.1:6878";
    private static final long SIN_IMAGEN_MS = 45_000;   // de abrir la opción a ver imagen
    private static final long PARADO_MS = 20_000;       // cargando tras haber tenido imagen

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout raiz;
    private SurfaceView superficie;
    private TextView esquina, panel, centro;

    private String titulo;
    private String[] ids, nombres;
    private int[] peersOpcion;      // peers de cada opción (de la lista, y en directo la actual)
    private boolean[] fallida;      // opciones que han fallado en esta sesión
    private int actual;
    private int fallosSeguidos;     // opciones seguidas que han fallado sin intervención
    private boolean reintentado;    // ya se reintentó una vez la opción actual
    private boolean parado;         // se ha dado la vuelta a todas: se espera al mando
    private boolean panelVisible = false;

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

        raiz = new FrameLayout(this);
        raiz.setBackgroundColor(Color.BLACK);
        superficie = new SurfaceView(this);
        raiz.addView(superficie, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        centro = texto(24);
        centro.setGravity(Gravity.CENTER);
        raiz.addView(centro, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        esquina = texto(15);
        esquina.setBackground(fondo());
        esquina.setPadding(dp(10), dp(4), dp(10), dp(4));
        FrameLayout.LayoutParams pe = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        pe.setMargins(0, dp(16), dp(24), 0);
        raiz.addView(esquina, pe);

        panel = texto(16);
        panel.setBackground(fondo());
        panel.setPadding(dp(16), dp(12), dp(16), dp(12));
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(420), -2, Gravity.BOTTOM | Gravity.START);
        pp.setMargins(dp(24), 0, 0, dp(24));
        raiz.addView(panel, pp);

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

    private GradientDrawable fondo() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xB0000000);
        g.setCornerRadius(dp(8));
        return g;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ------------------------------------------------------------------ opciones

    /** Abre la opción i: para la anterior, pide la sesión al motor y arranca el vídeo. */
    private void abrir(int i) {
        actual = ((i % ids.length) + ids.length) % ids.length;
        final int mia = ++sesion;
        reintentado = false;
        huboImagen = false;
        parado = false;
        desde = inicioOpcion = System.currentTimeMillis();
        peers = vel = velSubida = 0;
        descargado = 0;
        estadoMotor = "";
        soltarReproductor();
        pararSesion();
        fase = "Buscando el canal en el motor…";
        centro.setText(nombres[actual] + "\n" + fase);
        final String id = ids[actual];
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    JSONObject r = new JSONObject(Motor.get(MOTOR + "/ace/getstream?id=" + id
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

    /** La opción actual no va: se reintenta una vez si llegó a verse; si no, a la siguiente. */
    private void fallar(String motivo) {
        if (parado) return;
        anotar(nombres[actual] + ": " + motivo);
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
                        .setBufferDurationsMs(15_000, 50_000, 2_500, 5_000).build())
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
                    fallida[actual] = false;
                    fallosSeguidos = 0;
                    fase = "";
                    centro.setText(null);
                } else if (st == Player.STATE_BUFFERING) {
                    desde = System.currentTimeMillis();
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
                long espera = System.currentTimeMillis() - desde;
                if (!viendo) {
                    long limite = huboImagen ? PARADO_MS : SIN_IMAGEN_MS;
                    if (espera > limite) fallar(huboImagen ? "parado " + limite / 1000 + " s sin imagen"
                            : "sin imagen en " + limite / 1000 + " s");
                    else if (!huboImagen && fase.length() > 0)
                        centro.setText(nombres[actual] + "\n" + fase + "\n" + peers + " peers · " + vel + " KB/s · "
                                + (limite - espera) / 1000 + " s");
                }
            }
            pintar();
            handler.postDelayed(this, 1000);
        }
    };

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
                        if (a < peersOpcion.length) peersOpcion[a] = peers;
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
        esquina.setText(codigo + " · " + peers + " peers · " + vel + " KB/s");
        // Por defecto la pantalla va limpia; OK enseña la información.
        esquina.setVisibility(panelVisible ? View.VISIBLE : View.GONE);
        if (!panelVisible) { panel.setVisibility(View.GONE); return; }
        panel.setVisibility(View.VISIBLE);
        StringBuilder t = new StringBuilder();
        if (titulo.length() > 0) t.append(titulo).append('\n');
        t.append("Opción ").append(actual + 1).append(" de ").append(ids.length).append(": ").append(codigo).append('\n');
        t.append("Peers: ").append(peers).append(" · bajada ").append(vel).append(" KB/s · subida ").append(velSubida).append(" KB/s\n");
        t.append("Motor: ").append(estadoMotor.length() > 0 ? estadoMotor : "…")
                .append(" · descargado ").append(descargado / (1024 * 1024)).append(" MB\n");
        if (player != null && huboImagen) {
            long colchon = Math.max(0, player.getBufferedPosition() - player.getCurrentPosition()) / 1000;
            t.append("Colchón de vídeo: ").append(colchon).append(" s\n");
        }
        for (String h : historial) t.append("· ").append(h).append('\n');
        t.append("OK: ocultar · ←/→: otra opción · ↑: la de más peers · ↓: abrir en Ace Stream");
        panel.setText(t.toString());
    }

    // ------------------------------------------------------------------ mando

    @Override
    public boolean onKeyDown(int codigo, KeyEvent ev) {
        switch (codigo) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                panelVisible = !panelVisible;
                pintar();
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

    /** La opción con más peers (sin contar la actual ni las que han fallado). */
    private void irALaMejor() {
        int mejor = -1;
        for (int k = 0; k < ids.length; k++) {
            if (k == actual || fallida[k]) continue;
            if (mejor < 0 || peersOpcion[k] > peersOpcion[mejor]) mejor = k;
        }
        if (mejor < 0) { avisar("No hay otra opción disponible"); return; }
        avisar("Cambiando a " + nombres[mejor] + (peersOpcion[mejor] > 0 ? " (" + peersOpcion[mejor] + " peers)" : ""));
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
        Motor.ocupado = false;
        super.onDestroy();
    }
}
