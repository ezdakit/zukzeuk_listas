package org.acestream.engine.python;

import android.content.Context;

// Puente con libpyembedded.so (cerrada). El paquete y los nombres tienen que ser
// exactamente estos porque la librería exporta funciones JNI con este nombre.
public class PyEmbedded {
    public static boolean cargada = false;
    public static Throwable errorCarga = null;
    static {
        try {
            System.loadLibrary("pyembedded");
            cargada = true;
        } catch (Throwable e) {
            errorCarga = e;
        }
    }

    // Firma de la versión 3.1.80 (sacada de la app oficial). Devuelve <0 si falla.
    public native int runScript(Context context, String binary, String[] argv, String[] env, String workingDir, String stdLogPath, int[] pid);
    public native int waitPid(int pid);
    public static native String getCompiledABI();
}
