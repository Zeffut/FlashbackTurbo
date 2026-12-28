package fr.zeffut.flashbackturbo.telemetry;

import com.posthog.java.PostHog;
import fr.zeffut.flashbackturbo.FlashbackTurboClient;
import fr.zeffut.flashbackturbo.config.TurboConfig;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Façade statique de télémétrie PostHog. Anonyme, toujours active (sauf kill-switch config),
 * et STRICTEMENT fail-safe : aucune méthode ne propage jamais d'exception — un échec de
 * télémétrie ne doit jamais casser un export. Tout l'I/O réseau est asynchrone (géré par le SDK).
 */
public final class Telemetry {

    private static final String API_KEY = "phc_zdMj4p5wo8EvfVApjb2EbfUHJ76zgYGM5wAGz5YJC359";
    private static final String HOST = "https://eu.i.posthog.com";
    private static final String ID_FILENAME = "flashbackturbo_telemetry.json";

    private static volatile PostHog client; // null = désactivé ou init échoué → capture() no-op
    private static volatile String distinctId;
    private static volatile Map<String, Object> superProps = Map.of();
    private static final ExportContext EXPORT = new ExportContext();

    private Telemetry() {}

    /** Accès au contexte d'export partagé (jamais null). */
    public static ExportContext export() {
        return EXPORT;
    }

    /** Initialise le client. No-op total si la télémétrie est désactivée. Ne lève jamais. */
    public static void init() {
        try {
            if (!TurboConfig.current().enableTelemetry) {
                FlashbackTurboClient.LOGGER.info("[telemetry] désactivée (enableTelemetry=false)");
                return;
            }
            if (FabricLoader.getInstance().isDevelopmentEnvironment()) {
                FlashbackTurboClient.LOGGER.info("[telemetry] désactivée (environnement de développement)");
                return; // client reste null → capture()/captureForApp() no-op ; AutoUpdate continue de logger
            }
            Path idFile = FabricLoader.getInstance().getConfigDir().resolve(ID_FILENAME);
            distinctId = AnonymousId.loadOrCreate(idFile);
            superProps = DeviceProfile.collect();
            client = new PostHog.Builder(API_KEY).host(HOST).build();
            Runtime.getRuntime().addShutdownHook(new Thread(Telemetry::shutdown, "fbt-telemetry-shutdown"));
            net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(
                minecraft -> GpuInfo.captureFromGl());
            capture("fbt_mod_loaded", null);
            FlashbackTurboClient.LOGGER.info("[telemetry] initialisée (anonyme, host={})", HOST);
        } catch (Throwable t) {
            client = null;
            FlashbackTurboClient.LOGGER.debug("[telemetry] init échouée — télémétrie désactivée", t);
        }
    }

    /** Envoie un event. No-op si non initialisée. Ne lève jamais. */
    public static void capture(String event, Map<String, Object> props) {
        try {
            PostHog c = client;
            if (c == null || distinctId == null) return;
            Map<String, Object> merged = new HashMap<>(superProps);
            if (props != null) merged.putAll(props);
            c.capture(distinctId, event, merged);
        } catch (Throwable t) {
            FlashbackTurboClient.LOGGER.debug("[telemetry] capture('{}') échouée", event, t);
        }
    }

    /**
     * Comme {@link #capture}, mais segmente l'event sous un {@code app} explicite (ex. "autoupdate")
     * et attache source / versions MC & mod. Utilisé par les modules transverses (AutoUpdate) qui
     * partagent le projet PostHog. No-op si non initialisée (donc aussi en dev). Ne lève jamais.
     */
    public static void captureForApp(String app, String event, String source,
                                     String mcVersion, String modVersion, Map<String, Object> props) {
        try {
            PostHog c = client;
            if (c == null || distinctId == null) return;
            Map<String, Object> merged = new HashMap<>(superProps);
            if (props != null) merged.putAll(props);
            merged.put("app", app);
            if (source != null) merged.put("source", source);
            if (mcVersion != null) merged.put("mc_version", mcVersion);
            if (modVersion != null) merged.put("mod_version", modVersion);
            c.capture(distinctId, event, merged);
        } catch (Throwable t) {
            FlashbackTurboClient.LOGGER.debug("[telemetry] captureForApp('{}') échouée", event, t);
        }
    }

    /**
     * Signale un échec d'export à partir d'un {@link Throwable}, en routant tout texte par
     * {@link Sanitizer} (anti-PII). Fusionne le snapshot du contexte d'export courant puis clôt
     * ce contexte. No-op si non initialisée. Ne lève jamais.
     *
     * @param phase phase logique ("setup"/"export"/"unknown")
     * @param t     l'exception ayant interrompu l'export (peut être null)
     */
    public static void captureExportFailure(String phase, Throwable t) {
        try {
            Map<String, Object> props = new HashMap<>(EXPORT.snapshot(System.nanoTime()));
            props.put("phase", phase != null ? phase : "unknown");
            if (t != null) {
                props.put("exception_class", t.getClass().getName());
                props.put("message", Sanitizer.sanitizeMessage(t.getMessage()));
                props.put("top_frames", Sanitizer.topFrames(t, 8));
            }
            capture("fbt_export_failed", props);
            EXPORT.end();
        } catch (Throwable ignored) {
            FlashbackTurboClient.LOGGER.debug("[telemetry] captureExportFailure ignoré", ignored);
        }
    }

    /** Flush + ferme le client. Idempotent. Ne lève jamais. */
    public static void shutdown() {
        try {
            // Filet de sécurité : si un export était encore actif au moment du quit (donc jamais
            // terminé proprement), on le signale comme échoué avant de fermer le client.
            if (EXPORT.isActive()) {
                EXPORT.put("reason", "incomplete_shutdown");
                captureExportFailure("unknown", null);
            }
        } catch (Throwable t) {
            FlashbackTurboClient.LOGGER.debug("[telemetry] flush incomplete shutdown échoué", t);
        }
        try {
            PostHog c = client;
            if (c != null) c.shutdown();
        } catch (Throwable t) {
            FlashbackTurboClient.LOGGER.debug("[telemetry] shutdown échouée", t);
        }
    }
}
