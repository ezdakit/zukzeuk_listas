package org.acestream.engine.python;

import java.io.FileDescriptor;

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

    public native FileDescriptor runScript(String binary, String[] argv, String[] env, String workingDir, int[] pid);
    public native int waitPid(int pid);
    public static native String getCompiledABI();
}
