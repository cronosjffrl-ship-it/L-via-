package com.livia.app;

/** Funções nativas que conversam com o llama.cpp. */
public final class Llama {
    static { System.loadLibrary("livia"); }

    public interface TextCallback { void onText(byte[] utf8); }

    public static native boolean load(String modelPath, int threads, String nativeLibDir);
    public static native int generate(byte[] promptUtf8, int maxTokens, TextCallback cb);
    public static native void stop();

    private Llama() {}
}
