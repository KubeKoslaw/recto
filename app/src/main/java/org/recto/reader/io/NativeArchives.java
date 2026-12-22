package org.recto.reader.io;

import android.annotation.SuppressLint;

import java.io.IOException;

/** JNI bridge to the bundled C RAR and 7z decoders. */
final class NativeArchives {
    private static final boolean AVAILABLE = load();

    @SuppressLint("UnsafeDynamicallyLoadedCode") // Host .so path is set only by Gradle JVM unit tests; Android uses loadLibrary.
    private static boolean load() {
        String host = System.getProperty("recto.hostNative", "");
        try {
            if (!host.isEmpty()) System.load(host);
            else System.loadLibrary("recto_archives");
            return true;
        } catch (UnsatisfiedLinkError | SecurityException e) {
            return false;
        }
    }

    static boolean available() { return AVAILABLE; }

    static native long rarOpen(Seekable src) throws IOException;

    static native void rarSeek(long h, byte[] nameUtf8, long size, boolean fromStart, long offsetInEntry) throws IOException;

    static native int rarRead(long h, byte[] out, int off, int len) throws IOException;

    static native void rarClose(long h);

    static native long sevenZOpen(Seekable src) throws IOException;

    static native int sevenZCount(long h);

    static native String sevenZName(long h, int i);

    static native long sevenZSize(long h, int i);

    static native boolean sevenZIsDir(long h, int i);

    static native byte[] sevenZExtract(long h, int fileIndex) throws IOException;

    static native void sevenZClose(long h);

    private NativeArchives() {}
}
