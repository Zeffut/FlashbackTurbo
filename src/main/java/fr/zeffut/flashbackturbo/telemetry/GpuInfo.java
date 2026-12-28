package fr.zeffut.flashbackturbo.telemetry;

import java.util.LinkedHashMap;
import java.util.Map;

/** Informations GPU facultatives, lues une seule fois sur le thread client. */
public final class GpuInfo {

    private static volatile String vendor;
    private static volatile String renderer;

    private GpuInfo() {}

    /** Nom historique : les deux backends exposent les données en cache, sans appel GL. */
    public static void captureFromGl() {
        if (vendor != null) return;
        vendor = ""; // Une seule tentative, même si le périphérique est indisponible.
        try {
            var device = com.mojang.blaze3d.systems.RenderSystem.tryGetDevice();
            if (device == null) return;
            var info = device.getDeviceInfo();
            String v = info.vendorName();
            renderer = info.name();
            vendor = v == null ? "" : v;
        } catch (Throwable ignored) {
            // La télémétrie ne doit jamais interrompre le tick client.
        }
    }

    /** Propriétés à fusionner dans les super-properties. Vide si non capturé ou valeurs blanches. */
    public static Map<String, Object> snapshot() {
        Map<String, Object> p = new LinkedHashMap<>();
        String v = vendor, r = renderer;
        if (v != null && !v.isBlank()) p.put("gpu_vendor", v);
        if (r != null && !r.isBlank()) p.put("gpu_renderer", r);
        return p;
    }

    // --- test hooks ---
    static void resetForTest() { vendor = null; renderer = null; }
    static void setForTest(String v, String r) { vendor = v; renderer = r; }
}
