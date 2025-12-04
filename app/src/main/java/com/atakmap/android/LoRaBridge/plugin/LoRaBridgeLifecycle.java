package com.atakmap.android.LoRaBridge.plugin;

import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedList;

import com.atakmap.android.LoRaBridge.ChatMessage.MessageDatenbankObserver;
import com.atakmap.android.LoRaBridge.ChatMessage.IncomingGeoChatListener;
import com.atakmap.android.LoRaBridge.ChatMessage.OutgoingCoTEventInterceptor;
import com.atakmap.android.LoRaBridge.ChatMessage.MessageSyncService;
import com.atakmap.android.LoRaBridge.Contacts.ContactStore;
import com.atakmap.android.LoRaBridge.FlowgraphSetting.ParamsStore;
import com.atakmap.android.LoRaBridge.GenericMessage.CotSyncService;
import com.atakmap.android.LoRaBridge.JNI.FlowgraphEngine;
import com.atakmap.android.LoRaBridge.JNI.UsbHackrfManager;
import com.atakmap.android.LoRaBridge.JNI.UsbHackrfManagerHolder;
import com.atakmap.android.LoRaBridge.phy.UdpManager;
import com.atakmap.android.LoRaBridge.JNI.PluginNativeLoader;

import com.atakmap.android.maps.MapComponent;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.LoRaBridge.LoRaBridgeMapComponent;

import transapps.maps.plugin.lifecycle.Lifecycle;
import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.hardware.usb.UsbDeviceConnection;

import com.atakmap.comms.CommsMapComponent;
import com.atakmap.coremap.log.Log;
import android.os.Handler;
import android.os.Looper;
/**
 * LoRaBridgeLifecycle
 *
 * Main lifecycle entry point for the LoRaBridge ATAK plugin.
 * This class integrates the plugin with ATAK's Lifecycle API and manages
 * initialization, teardown, USB handling, native engine startup, map components,
 * and synchronization services.
 *
 * Responsibilities:
 *  - Validate that the host provides an ATAK MapView
 *  - Create and manage the LoRaBridgeMapComponent overlay
 *  - Initialize shared stores (ContactStore, ParamsStore)
 *  - Initialize and start UdpManager, FlowgraphEngine and native libraries
 *  - Bind USB HackRF handling (UsbHackrfManager)
 *  - Start message synchronization services (chat and CoT)
 *  - Register outgoing CoT interceptors
 */
public class LoRaBridgeLifecycle implements Lifecycle {

    private final Context pluginContext;
    private final Collection<MapComponent> overlays;
    private MapView mapView;
    private Activity hostActivity;

    private IncomingGeoChatListener incomingGeoChatListener;
    private MessageDatenbankObserver messageDatenbankObserver;
    private MessageSyncService syncService;
    private final static String TAG = "LoRaBridgeLifecycle";
    private android.hardware.usb.UsbDeviceConnection hackrfConn;
    private final Handler main = new Handler(Looper.getMainLooper());
    private UsbHackrfManager usbMgr;
    public LoRaBridgeLifecycle(Context ctx) {
        this.pluginContext = ctx;
        this.overlays = new LinkedList<>();
        this.mapView = null;
    }
    /**
     * Called when the host configuration changes
     * (orientation, locale, screen size etc).
     */
    @Override
    public void onConfigurationChanged(Configuration arg0) {
        for (MapComponent c : this.overlays)
            c.onConfigurationChanged(arg0);
    }
    /**
     * Called when the plugin is created.
     * Validates MapView compatibility, creates overlay components,
     * and initializes persistent stores.
     */
    @Override
    public void onCreate(final Activity arg0,
                         final transapps.mapi.MapView arg1) {
        Log.d(TAG, "onCreate: this=" + System.identityHashCode(this)
                + " act=" + (arg0==null?"null":arg0.getClass().getSimpleName())
                + " mv=" + (arg1==null?"null":"ok"));
        this.hostActivity = arg0;
        if (arg1 == null || !(arg1.getView() instanceof MapView)) {
            Log.w(TAG, "This plugin is only compatible with ATAK MapView");
            return;
        }
        Log.d(TAG, "hostActivity ist " + hostActivity);
        this.mapView = (MapView) arg1.getView();
        this.overlays.add(new LoRaBridgeMapComponent());
        // Create each overlay component
        Iterator<MapComponent> iter = this.overlays.iterator();
        LoRaBridgeMapComponent c;
        while (iter.hasNext()) {
            c = (LoRaBridgeMapComponent) iter.next();
            try {
                c.onCreate(this.pluginContext,
                        arg0.getIntent(),
                        this.mapView,
                        hostActivity);
            } catch (Exception e) {
                Log.w(TAG,
                        "Unhandled exception trying to create overlays MapComponent",
                        e);
                iter.remove();
            }
        }

    // Initialize shared stores
        ContactStore.init(mapView);
        ParamsStore.init(mapView);
    }
    /**
     * Called when plugin is being destroyed.
     * Stops native engine, USB manager, UDP manager, and destroys overlays.
     */
    @Override
    public void onDestroy() {
        try {
            FlowgraphEngine.get().stop();
        } catch (Throwable ignore) {}
        UdpManager.getInstance().stop();
        try {
            if (usbMgr != null) usbMgr.stop();
        } catch (Throwable ignore) {}

        for (MapComponent c : this.overlays)
            c.onDestroy(this.pluginContext, this.mapView);
    }
    /**
     * Called when ATAK finishes plugin execution.
     * (No matching method in MapComponent.)
     */
    @Override
    public void onFinish() {
        // XXX - no corresponding MapComponent method
    }
    /**
     * Called when plugin is paused by ATAK.
     */
    @Override
    public void onPause() {
        for (MapComponent c : this.overlays)
            c.onPause(this.pluginContext, this.mapView);
    }
    /**
     * Called when plugin is resumed by ATAK.
     */
    @Override
    public void onResume() {
        for (MapComponent c : this.overlays)
            c.onResume(this.pluginContext, this.mapView);
        if (usbMgr != null && !FlowgraphEngine.get().isBusy()) usbMgr.probeNow();
    }

    /**
     * Called when ATAK starts the plugin.
     * Initializes native libraries, USB manager, sync services, and UDP subsystem.
     */
    @Override
    public void onStart() {
        for (MapComponent c : this.overlays)
            c.onStart(this.pluginContext, this.mapView);

        final Context app = (hostActivity != null)
                ? hostActivity.getApplicationContext()
                : pluginContext;

        final Context initCtx =
                (pluginContext != null) ? this.pluginContext:
                        (hostActivity != null) ? hostActivity.getApplicationContext() :
                                this.mapView.getContext().getApplicationContext();
        // Load native libraries (JNI)
        PluginNativeLoader.init(initCtx);
        // -------------------------
        // Initialize HackRF USB manager
        // -------------------------
        if (usbMgr == null) {
            usbMgr = new UsbHackrfManager(app, "com.atakmap.android.LoRaBridge.USB_PERMISSION");
            UsbHackrfManagerHolder.set(usbMgr);
            usbMgr.setListener(new UsbHackrfManager.Listener() {
                /** Called when HackRF is ready and permission granted */
                @Override public void onHackrfReady(UsbDeviceConnection conn) {
                    FlowgraphEngine.get().startWithConnection(conn);
                }
                /** Called when HackRF disconnects */
                @Override public void onHackrfDetached() {
                    FlowgraphEngine.get().stop();
                }
                /** Called when user denies USB permission */
                @Override public void onPermissionDenied() {
                    Log.w(TAG, "USB permission denied");
                }
            });
        }
        usbMgr.start();
        // -------------------------
        // Messaging and synchronization
        // -------------------------

        if (incomingGeoChatListener == null) {
            incomingGeoChatListener = new IncomingGeoChatListener(MapView.getMapView().getContext());
        }

        if (hostActivity != null) {
            messageDatenbankObserver = new MessageDatenbankObserver(
                    pluginContext,
                    hostActivity
            );
        }

        syncService = MessageSyncService.getInstance(pluginContext);

        // UDP subsystem
        UdpManager.getInstance().start();

        // CoT synchronization
        CotSyncService.getInstance(pluginContext);

        Log.d(TAG, "Flowgraph and sync services initialized");

        // Intercepts outgoing CoT events before ATAK sends them
        CommsMapComponent.getInstance().registerPreSendProcessor(
                new OutgoingCoTEventInterceptor(pluginContext)
        );

        Log.d(TAG, "onStart done");
    }
    /**
     * Called when the plugin stops.
     * Cleans up listeners and services.
     */
    @Override
    public void onStop() {

        for (MapComponent c : overlays) {
            c.onStop(pluginContext, mapView);
        }

        if (incomingGeoChatListener != null) {
            incomingGeoChatListener.shutdown();
            incomingGeoChatListener = null;
        }

        if (syncService != null) {
            syncService.shutdown();
            syncService = null;
        }

        UdpManager.getInstance().stop();
    }
}

