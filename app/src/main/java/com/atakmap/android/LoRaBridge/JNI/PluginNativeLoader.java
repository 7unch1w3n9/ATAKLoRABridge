package com.atakmap.android.LoRaBridge.JNI;

import android.content.Context;
import android.system.Os;
import android.system.ErrnoException;
import android.util.Log;

/**
 * PluginNativeLoader
 *
 * Responsible for loading all native libraries required by the LoRaBridge plugin.
 * This class configures environment variables such as SOAPY_SDR_PLUGIN_PATH
 * and then loads a fixed set of native shared objects (.so files).
 *
 * Characteristics:
 * - Called once during plugin startup (Lifecycle.onStart)
 * - Ensures native libs are loaded only a single time
 * - Handles repeated loads gracefully by ignoring “already opened by ClassLoader”
 * - Exposes no public constructor (utility class)
 *
 * Libraries loaded:
 *   - usb1.0          → libusb for Android
 *   - hackrf          → official HackRF driver
 *   - SoapySDR        → generic SDR framework
 *   - HackRFSupport   → SoapySDR hardware module for HackRF
 *   - atak            → The Rust JNI bridge compiled by the plugin
 *
 * These names correspond to System.loadLibrary("name").
 */
public final class PluginNativeLoader {

    private static final String TAG = "PluginNativeLoader";

    /** Tracks whether libraries have been loaded */
    private static boolean sLoaded = false;

    /**
     * Initialize and load all native libraries.
     * Safe to call multiple times; actual loading occurs only once.
     *
     * @param ctx Application context used to obtain nativeLibraryDir
     */
    public static synchronized void init(Context ctx) {
        if (sLoaded) return;

        // Export SoapySDR plugin directory so native code can discover hardware drivers
        try {
            Os.setenv(
                    "SOAPY_SDR_PLUGIN_PATH",
                    ctx.getApplicationInfo().nativeLibraryDir,
                    true
            );
        } catch (ErrnoException ignore) {}

        // Enable SoapySDR debug logging for troubleshooting
        try {
            Os.setenv("SOAPY_SDR_LOG_LEVEL", "DEBUG", true);
        } catch (ErrnoException ignore) {}


        //
//        // Optional: Enable libusb debug output
//        try { Os.setenv("LIBUSB_DEBUG", "1", true); }
//        catch (ErrnoException ignore) {}
        //


        // Load native libraries in a controlled and safe manner.
        // If any library is already loaded by the JVM,
        // safeLoad will detect and ignore the specific exception.
        safeLoad("usb1.0");
        safeLoad("hackrf");
        safeLoad("SoapySDR");
        safeLoad("HackRFSupport");
        safeLoad("atak");   // Your Rust JNI library

        sLoaded = true;
    }

    /**
     * Load a library but ignore the harmless "already opened" error.
     *
     * @param lib Native library base name (as used in System.loadLibrary)
     */
    private static void safeLoad(String lib) {
        try {
            System.loadLibrary(lib);
        } catch (UnsatisfiedLinkError e) {
            // Some native libs are loaded automatically by Android classloaders.
            // System.loadLibrary() will throw an error, but it's safe to ignore it.
            String msg = String.valueOf(e.getMessage());
            if (msg.contains("already opened by ClassLoader")) {
                Log.w(TAG, lib + " already loaded, ignore");
            } else {
                throw e; // rethrow unexpected errors
            }
        }
    }
}
