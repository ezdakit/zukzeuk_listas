package io.github.ezdakit.kiroltv;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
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

/**
 * Reproduce un canal de Acestream con el motor de la propia APK.
 * Recibe el id (40 caracteres) en el extra "id". Atrás cierra y para la sesión.
 */
public class Reproductor extends Activity {
    static final String EXTRA_ID = "id";
    private static final String TAG = "KirolReproductor";
    private static final long ESPERA_MOTOR_MS = 120_000;
    private static final long ESPERA_FUENTES_MS = 90_000;
    private static final int REINTENTOS = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout raiz;
    private SurfaceView superficie;
    private TextView aviso;
    private ExoPlayer player;
    private String id;
    private volatile String urlStat, urlComando, urlVideo;
    private volatile boolean cerrando;
    private int reintentos;
    private volatile int sesion;
    private volatile boolean cambiandoVpn;
    private long inicioSesion;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        id = getIntent().getStringExtra(EXTRA_ID);
        Uri datos = getIntent().getData();
        if (id == null && datos != null) {
            // acestream://<id> (o …?id=<id>) desde otra app
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("([0-9a-fA-F]{40})").matcher(datos.toString());
            if (m.find()) id = m.group(1).toLowerCase();
        }

        raiz = new FrameLayout(this);
        raiz.setBackgroundColor(Color.BLACK);
        superficie = new SurfaceView(this);
        raiz.addView(superficie, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        aviso = new TextView(this);
        aviso.setTextColor(0xFFDDDDDD);
        aviso.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        aviso.setGravity(Gravity.CENTER);
        aviso.setShadowLayer(4, 0, 0, Color.BLACK);
        aviso.setPadding(48, 48, 48, 48);
        raiz.addView(aviso, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(raiz);

        if (id == null || !id.matches("[0-9a-fA-F]{40}")) {
            mostrar("Canal no válido");
            return;
        }
        mostrar("Conectando…\n" + Vpn.estado);
        MotorServicio.arrancar(this);
        new Thread(this::abrirSesion, "sesion").start();
    }

    private void mostrar(final String texto) {
        handler.post(() -> {
            aviso.setText(texto == null ? null : texto + "\n\n" + pista());
            aviso.setVisibility(texto == null ? View.GONE : View.VISIBLE);
        });
    }

    private String pista() {
        return Vpn.quiere(this) ? "OK: quitar la VPN" : "OK: poner la VPN";
    }

    /** OK del mando: enciende o apaga la VPN, reinicia el motor y vuelve a abrir el canal. */
    @Override
    public boolean onKeyDown(int codigo, android.view.KeyEvent ev) {
        if (codigo == android.view.KeyEvent.KEYCODE_DPAD_CENTER || codigo == android.view.KeyEvent.KEYCODE_ENTER
                || codigo == android.view.KeyEvent.KEYCODE_BUTTON_A || codigo == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (!cambiandoVpn && id != null) cambiarVpn();
            return true;
        }
        return super.onKeyDown(codigo, ev);
    }

    private void cambiarVpn() {
        cambiandoVpn = true;
        final boolean poner = !Vpn.quiere(this);
        sesion++;
        if (player != null) { player.release(); player = null; }
        final String cmd = urlComando;
        urlStat = urlComando = urlVideo = null;
        new Thread(() -> {
            try {
                if (cmd != null) try { Motor.get(cmd + "?method=stop", 5000); } catch (Exception ignored) { }
                if (poner && android.net.VpnService.prepare(this) != null) {
                    mostrar("Para poner la VPN, cierra la app y ábrela otra vez:\nAndroid te pedirá permiso.");
                    Vpn.guardar(this, true);
                    return;
                }
                Vpn.guardar(this, poner);
                mostrar(poner ? "Poniendo la VPN…" : "Quitando la VPN…");
                if (poner) Vpn.activar(this); else Vpn.desactivar();
                mostrar("Reiniciando el motor…\n" + Vpn.estado);
                MotorServicio.reiniciar(this);
                reintentos = 0;
                new Thread(this::abrirSesion, "sesion").start();
            } catch (Exception e) {
                mostrar("Error: " + e.getMessage());
            } finally {
                cambiandoVpn = false;
            }
        }, "vpn-cambio").start();
    }

    /** Espera al motor, abre la sesión del canal y arranca el reproductor. */
    private void abrirSesion() {
        final int mia = sesion;
        try {
            long t0 = System.currentTimeMillis();
            while (!Motor.responde()) {
                if (cerrando) return;
                if (System.currentTimeMillis() - t0 > ESPERA_MOTOR_MS) {
                    mostrar("El motor no responde.\n" + MotorServicio.estado);
                    return;
                }
                mostrar(MotorServicio.estado);
                Thread.sleep(1000);
            }
            mostrar("Buscando el canal…");
            JSONObject r = Motor.get(Motor.BASE + "/ace/getstream?id=" + id + "&format=json", 60_000);
            if (!r.isNull("error")) {
                mostrar("No se pudo abrir el canal:\n" + r.optString("error"));
                return;
            }
            JSONObject s = r.getJSONObject("response");
            urlVideo = s.getString("playback_url");
            urlStat = s.optString("stat_url", null);
            urlComando = s.optString("command_url", null);
            inicioSesion = System.currentTimeMillis();
            Log.i(TAG, "Sesión abierta: " + urlVideo);
            handler.post(this::reproducir);
            vigilar(mia);
        } catch (Exception e) {
            Log.w(TAG, "Fallo al abrir el canal", e);
            if (!cerrando) mostrar("No se pudo abrir el canal.\n" + e.getMessage());
        }
    }

    private void reproducir() {
        if (cerrando) return;
        if (player != null) player.release();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(30_000)
                .setReadTimeoutMs(60_000)
                .setAllowCrossProtocolRedirects(true);
        player = new ExoPlayer.Builder(this)
                .setLoadControl(new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(15_000, 50_000, 2_500, 5_000).build())
                .build();
        player.setVideoSurfaceView(superficie);
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int st) {
                if (st == Player.STATE_READY) {
                    Log.i(TAG, "Reproduciendo");
                    reintentos = 0;
                    mostrar(null);
                } else if (st == Player.STATE_BUFFERING) {
                    mostrar("Cargando…");
                } else if (st == Player.STATE_ENDED) {
                    reintentar("El canal se ha cortado");
                }
            }
            @Override public void onPlayerError(PlaybackException e) {
                Log.w(TAG, "Error del reproductor", e);
                reintentar("Error de vídeo: " + e.getErrorCodeName());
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

    private void reintentar(String motivo) {
        if (cerrando) return;
        if (reintentos++ < REINTENTOS) {
            mostrar(motivo + "\nReintentando…");
            handler.postDelayed(this::reproducir, 2000);
        } else {
            mostrar(motivo + "\nPrueba otra opción del canal.");
        }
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

    /** Mientras no hay imagen, enseña cuántas fuentes tiene el canal. */
    private void vigilar(int mia) {
        while (!cerrando && urlStat != null && mia == sesion) {
            try {
                Thread.sleep(2000);
                boolean listo = player != null && aviso.getVisibility() == View.GONE;
                if (listo) continue;
                JSONObject s = Motor.get(urlStat, 10_000).optJSONObject("response");
                if (s == null) continue;
                int peers = s.optInt("peers"), vel = s.optInt("speed_down");
                Log.i(TAG, "Estado " + s.optString("status") + " peers=" + peers + " vel=" + vel);
                if (peers == 0 && System.currentTimeMillis() - inicioSesion > ESPERA_FUENTES_MS) {
                    mostrar("Este canal no tiene fuentes ahora mismo.\nPrueba otra opción.");
                    return;
                }
                if (mia != sesion) return;
                mostrar("Cargando…\n" + peers + " fuentes · " + vel + " KB/s\n" + Vpn.estado);
            } catch (Exception ignored) { }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Al salir del reproductor (Atrás o Inicio) se cierra la sesión.
        finish();
    }

    @Override
    protected void onDestroy() {
        cerrando = true;
        handler.removeCallbacksAndMessages(null);
        if (player != null) { player.release(); player = null; }
        final String cmd = urlComando;
        if (cmd != null) new Thread(() -> {
            try { Motor.get(cmd + "?method=stop", 5000); } catch (Exception ignored) { }
        }).start();
        super.onDestroy();
    }
}
