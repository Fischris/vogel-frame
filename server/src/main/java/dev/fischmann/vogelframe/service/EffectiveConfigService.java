package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class EffectiveConfigService {
    private static final Logger log = LoggerFactory.getLogger(EffectiveConfigService.class);

    public record Snapshot(
            int refreshIntervalMinutes,
            FrameProperties.SpeedQueue speedQueue,
            FrameProperties.QuietHours quietHours,
            FrameProperties.Selection selection,
            FrameProperties.Processing processing
    ) {
    }

    public record ConfigWarning(
            int lineNumber,
            String key,
            String originalLine,
            String inputValue,
            String reason,
            String fallbackValue
    ) {
    }

    public record ApplyResult(Set<String> changedKeys, List<ConfigWarning> warnings) {
    }

    private final FrameProperties defaults;
    private final RemoteConfigParser parser;
    private final AtomicReference<Snapshot> current;

    public EffectiveConfigService(FrameProperties defaults, RemoteConfigParser parser) {
        this.defaults = defaults;
        this.parser = parser;
        this.current = new AtomicReference<>(fromDefaults());
    }

    public Snapshot current() {
        return current.get();
    }

    public ApplyResult applyRemoteConfig(String content) {
        Snapshot previous = current.get();
        List<ConfigWarning> warnings = new ArrayList<>();
        RemoteConfigParser.Result parsed = parser.parse(content);
        for (RemoteConfigParser.Warning warning : parsed.warnings()) {
            ConfigWarning structured = new ConfigWarning(
                    warning.line(), warning.key(), warning.originalLine(), warning.inputValue(),
                    parserWarningReason(warning),
                    fallbackValue(warning.key()));
            warnings.add(structured);
            logWarning(structured);
        }

        int refresh = defaults.refreshIntervalMinutes();
        boolean speedEnabled = defaults.speedQueue().enabled();
        int speedInterval = defaults.speedQueue().intervalMinutes();
        boolean quietEnabled = defaults.quietHours().enabled();
        String quietStart = defaults.quietHours().start();
        String quietEnd = defaults.quietHours().end();
        RemoteConfigParser.Entry quietEnabledEntry = null;
        RemoteConfigParser.Entry quietStartEntry = null;
        RemoteConfigParser.Entry quietEndEntry = null;
        boolean newImagesFirst = defaults.selection().newImagesFirst();
        boolean recencyEnabled = defaults.selection().recency().enabled();
        int recentPool = defaults.selection().recency().recentPoolSize();
        int recentWeight = defaults.selection().recency().recentWeightPercent();
        double sCurve = defaults.processing().sCurveStrength();
        double colorBoost = defaults.processing().colorBoost();
        double autocontrast = defaults.processing().autocontrastCutoff();
        double sharpness = defaults.processing().sharpness();
        double dither = defaults.processing().ditherStrength();

        for (RemoteConfigParser.Entry entry : parsed.entries()) {
            String key = entry.key();
            try {
                switch (key) {
                    case "refresh-interval-minutes" ->
                            refresh = integer(entry, 1, 1440);
                    case "speed-queue.enabled" ->
                            speedEnabled = bool(entry);
                    case "speed-queue.interval-minutes" ->
                            speedInterval = integer(entry, 1, 120);
                    case "quiet-hours.enabled" -> {
                            quietEnabled = bool(entry);
                            quietEnabledEntry = entry;
                    }
                    case "quiet-hours.start" -> {
                            quietStart = time(entry);
                            quietStartEntry = entry;
                    }
                    case "quiet-hours.end" -> {
                            quietEnd = time(entry);
                            quietEndEntry = entry;
                    }
                    case "selection.new-images-first" ->
                            newImagesFirst = bool(entry);
                    case "selection.recency.enabled" ->
                            recencyEnabled = bool(entry);
                    case "selection.recency.recent-pool-size" ->
                            recentPool = integer(entry, 1, 1000);
                    case "selection.recency.recent-weight-percent" ->
                            recentWeight = integer(entry, 0, 100);
                    case "processing.s-curve-strength" ->
                            sCurve = decimal(entry, 0, 1);
                    case "processing.color-boost" ->
                            colorBoost = decimal(entry, 0.5, 2);
                    case "processing.autocontrast-cutoff" ->
                            autocontrast = decimal(entry, 0, 20);
                    case "processing.sharpness" ->
                            sharpness = decimal(entry, 0, 3);
                    case "processing.dither-strength" ->
                            dither = decimal(entry, 0, 1);
                    default -> throw new IllegalStateException("Parser gab einen nicht erlaubten Schlüssel zurück.");
                }
            } catch (IllegalArgumentException exc) {
                ConfigWarning warning = new ConfigWarning(entry.line(), key, entry.originalLine(), entry.value(),
                        exc.getMessage(), fallbackValue(key));
                warnings.add(warning);
                logWarning(warning);
                switch (key) {
                    case "refresh-interval-minutes" -> refresh = defaults.refreshIntervalMinutes();
                    case "speed-queue.enabled" -> speedEnabled = defaults.speedQueue().enabled();
                    case "speed-queue.interval-minutes" -> speedInterval = defaults.speedQueue().intervalMinutes();
                    case "quiet-hours.enabled" -> quietEnabled = defaults.quietHours().enabled();
                    case "quiet-hours.start" -> quietStart = defaults.quietHours().start();
                    case "quiet-hours.end" -> quietEnd = defaults.quietHours().end();
                    case "selection.new-images-first" -> newImagesFirst = defaults.selection().newImagesFirst();
                    case "selection.recency.enabled" -> recencyEnabled = defaults.selection().recency().enabled();
                    case "selection.recency.recent-pool-size" ->
                            recentPool = defaults.selection().recency().recentPoolSize();
                    case "selection.recency.recent-weight-percent" ->
                            recentWeight = defaults.selection().recency().recentWeightPercent();
                    case "processing.s-curve-strength" -> sCurve = defaults.processing().sCurveStrength();
                    case "processing.color-boost" -> colorBoost = defaults.processing().colorBoost();
                    case "processing.autocontrast-cutoff" -> autocontrast = defaults.processing().autocontrastCutoff();
                    case "processing.sharpness" -> sharpness = defaults.processing().sharpness();
                    case "processing.dither-strength" -> dither = defaults.processing().ditherStrength();
                    default -> throw new IllegalStateException("Parser gab einen nicht erlaubten Schlüssel zurück.");
                }
            }
        }

        if (quietEnabled && quietStart.equals(quietEnd)) {
            RemoteConfigParser.Entry source = quietEndEntry != null ? quietEndEntry
                    : quietStartEntry != null ? quietStartEntry : quietEnabledEntry;
            ConfigWarning warning = new ConfigWarning(
                    source == null ? 0 : source.line(),
                    "quiet-hours.start / quiet-hours.end",
                    source == null ? "application.yaml" : source.originalLine(),
                    quietStart,
                    "Start- und Endzeit der Nachtruhe dürfen nicht identisch sein; erwartet werden unterschiedliche "
                            + "gültige Uhrzeiten im Format HH:mm.",
                    defaults.quietHours().start() + " bis " + defaults.quietHours().end());
            warnings.add(warning);
            logWarning(warning);
            quietStart = defaults.quietHours().start();
            quietEnd = defaults.quietHours().end();
        }

        Snapshot next = new Snapshot(refresh,
                new FrameProperties.SpeedQueue(speedEnabled, speedInterval,
                        defaults.speedQueue().victimRefundThresholdRatio()),
                new FrameProperties.QuietHours(quietEnabled, quietStart, quietEnd),
                new FrameProperties.Selection(newImagesFirst,
                        new FrameProperties.Recency(recencyEnabled, recentPool, recentWeight)),
                new FrameProperties.Processing(defaults.processing().width(), defaults.processing().height(),
                        sCurve, colorBoost, autocontrast, sharpness, dither));
        current.set(next);
        Set<String> changed = changedValues(previous, next);
        if (!changed.isEmpty()) {
            log.info("Remote-Konfiguration geändert: {}", String.join(", ", changed));
        }
        return new ApplyResult(changed, List.copyOf(warnings));
    }

    private String fallbackValue(String key) {
        return switch (key) {
            case "refresh-interval-minutes" -> Integer.toString(defaults.refreshIntervalMinutes());
            case "speed-queue.enabled" -> Boolean.toString(defaults.speedQueue().enabled());
            case "speed-queue.interval-minutes" -> Integer.toString(defaults.speedQueue().intervalMinutes());
            case "quiet-hours.enabled" -> Boolean.toString(defaults.quietHours().enabled());
            case "quiet-hours.start" -> defaults.quietHours().start();
            case "quiet-hours.end" -> defaults.quietHours().end();
            case "selection.new-images-first" -> Boolean.toString(defaults.selection().newImagesFirst());
            case "selection.recency.enabled" -> Boolean.toString(defaults.selection().recency().enabled());
            case "selection.recency.recent-pool-size" ->
                    Integer.toString(defaults.selection().recency().recentPoolSize());
            case "selection.recency.recent-weight-percent" ->
                    Integer.toString(defaults.selection().recency().recentWeightPercent());
            case "processing.s-curve-strength" -> Double.toString(defaults.processing().sCurveStrength());
            case "processing.color-boost" -> Double.toString(defaults.processing().colorBoost());
            case "processing.autocontrast-cutoff" -> Double.toString(defaults.processing().autocontrastCutoff());
            case "processing.sharpness" -> Double.toString(defaults.processing().sharpness());
            case "processing.dither-strength" -> Double.toString(defaults.processing().ditherStrength());
            case "poll-interval-ms" -> Long.toString(defaults.pollIntervalMs());
            case "min-refresh-cooldown-seconds" -> Integer.toString(defaults.minRefreshCooldownSeconds());
            case "processing.width" -> Integer.toString(defaults.processing().width());
            case "processing.height" -> Integer.toString(defaults.processing().height());
            case "default-weight" -> Integer.toString(defaults.defaultWeight());
            case "priority-folder-regex" -> defaults.priorityFolderRegex() == null
                    ? "nicht gesetzt" : defaults.priorityFolderRegex();
            case "speed-queue.victim-refund-threshold-ratio" ->
                    Double.toString(defaults.speedQueue().victimRefundThresholdRatio());
            case "camera.max-upload-bytes" -> Integer.toString(defaults.camera().maxUploadBytes());
            case "inbox.enabled" -> Boolean.toString(defaults.inbox().enabled());
            case "inbox.source-folder" -> defaults.inbox().sourceFolder();
            case "inbox.target-folder-ends-with" -> defaults.inbox().targetFolderEndsWith();
            case "inbox.max-files-per-cycle" -> Integer.toString(defaults.inbox().maxFilesPerCycle());
            default -> "Der Wert aus application.yaml bleibt unverändert.";
        };
    }

    private static String parserWarningReason(RemoteConfigParser.Warning warning) {
        String expected = expectedFormat(warning.key());
        return expected == null ? warning.reason() : warning.reason() + " Erwartet wird: " + expected + ".";
    }

    private static String expectedFormat(String key) {
        return switch (key) {
            case "refresh-interval-minutes" -> "eine ganze Zahl von 1 bis 1440";
            case "speed-queue.enabled", "quiet-hours.enabled", "selection.new-images-first",
                    "selection.recency.enabled" -> "true oder false";
            case "speed-queue.interval-minutes" -> "eine ganze Zahl von 1 bis 120";
            case "quiet-hours.start", "quiet-hours.end" -> "eine gültige Uhrzeit im Format HH:mm";
            case "selection.recency.recent-pool-size" -> "eine ganze Zahl von 1 bis 1000";
            case "selection.recency.recent-weight-percent" -> "eine ganze Zahl von 0 bis 100";
            case "processing.s-curve-strength", "processing.dither-strength" ->
                    "eine Dezimalzahl mit Punkt oder Komma von 0.0 bis 1.0";
            case "processing.color-boost" -> "eine Dezimalzahl mit Punkt oder Komma von 0.5 bis 2.0";
            case "processing.autocontrast-cutoff" -> "eine Dezimalzahl mit Punkt oder Komma von 0.0 bis 20.0";
            case "processing.sharpness" -> "eine Dezimalzahl mit Punkt oder Komma von 0.0 bis 3.0";
            default -> null;
        };
    }

    private static void logWarning(ConfigWarning warning) {
        log.warn("Remote-Konfiguration, Zeile {}: Einstellung '{}', Eingabe '{}': {} Verwendeter Standardwert: {}.",
                warning.lineNumber(), warning.key(), warning.inputValue(), warning.reason(), warning.fallbackValue());
    }

    public String defaultTemplate() {
        Snapshot cfg = fromDefaults();
        return """
                # Einstellungen für den Bilderrahmen
                # Änderungen werden automatisch beim nächsten Abgleich übernommen.
                #
                # Anzeigezeiten
                # Minuten: 1 bis 1440 (1 Minute bis 24 Stunden)
                refresh-interval-minutes = %d
                #
                # Neue Bilder und schnelle Import-Warteschlange
                # true oder false; Dauer: 1 bis 120 Minuten
                selection.new-images-first = %s
                speed-queue.enabled = %s
                speed-queue.interval-minutes = %d
                #
                # Nachtruhe (24-Stunden-Format HH:mm)
                quiet-hours.enabled = %s
                quiet-hours.start = "%s"
                quiet-hours.end = "%s"
                #
                # Experten-Einstellungen: Bildauswahl
                # Poolgröße: 1 bis 1000; Gewicht neuer Bilder: 0 bis 100 Prozent
                selection.recency.enabled = %s
                selection.recency.recent-pool-size = %d
                selection.recency.recent-weight-percent = %d
                #
                # Experten-Einstellungen: Bilddarstellung
                # S-Kurve / Dithering: 0.0 bis 1.0; Farbverstärkung: 0.5 bis 2.0
                # Kontrast: 0.0 bis 20.0; Schärfe: 0.0 bis 3.0
                processing.s-curve-strength = %s
                processing.color-boost = %s
                processing.autocontrast-cutoff = %s
                processing.sharpness = %s
                processing.dither-strength = %s
                """.formatted(cfg.refreshIntervalMinutes(), cfg.selection().newImagesFirst(),
                cfg.speedQueue().enabled(), cfg.speedQueue().intervalMinutes(), cfg.quietHours().enabled(),
                cfg.quietHours().start(), cfg.quietHours().end(), cfg.selection().recency().enabled(),
                cfg.selection().recency().recentPoolSize(), cfg.selection().recency().recentWeightPercent(),
                cfg.processing().sCurveStrength(), cfg.processing().colorBoost(),
                cfg.processing().autocontrastCutoff(), cfg.processing().sharpness(),
                cfg.processing().ditherStrength());
    }

    private Snapshot fromDefaults() {
        return new Snapshot(defaults.refreshIntervalMinutes(), defaults.speedQueue(), defaults.quietHours(),
                defaults.selection(), defaults.processing());
    }

    private static int integer(RemoteConfigParser.Entry entry, int min, int max) {
        try {
            int value = Integer.parseInt(entry.value());
            if (value < min || value > max) {
                throw new IllegalArgumentException("Erwartet wird eine ganze Zahl von " + min + " bis " + max + ".");
            }
            return value;
        } catch (NumberFormatException exc) {
            throw new IllegalArgumentException("Erwartet wird eine ganze Zahl von " + min + " bis " + max + ".", exc);
        }
    }

    private static boolean bool(RemoteConfigParser.Entry entry) {
        if ("true".equalsIgnoreCase(entry.value())) {
            return true;
        }
        if ("false".equalsIgnoreCase(entry.value())) {
            return false;
        }
        throw new IllegalArgumentException("true oder false erwartet");
    }

    private static String time(RemoteConfigParser.Entry entry) {
        if (!entry.value().matches("\\d{2}:\\d{2}")) {
            throw new IllegalArgumentException("Erwartet wird eine gültige Uhrzeit im Format HH:mm.");
        }
        try {
            LocalTime.parse(entry.value());
            return entry.value();
        } catch (DateTimeParseException exc) {
            throw new IllegalArgumentException("Erwartet wird eine gültige Uhrzeit im Format HH:mm.", exc);
        }
    }

    private static double decimal(RemoteConfigParser.Entry entry, double min, double max) {
        try {
            double value = Double.parseDouble(entry.value().replace(',', '.'));
            if (!Double.isFinite(value) || value < min || value > max) {
                throw decimalRange(min, max);
            }
            return value;
        } catch (NumberFormatException exc) {
            throw decimalRange(min, max, exc);
        }
    }

    private static IllegalArgumentException decimalRange(double min, double max) {
        return new IllegalArgumentException("Erwartet wird eine Dezimalzahl mit Punkt oder Komma von "
                + min + " bis " + max + ".");
    }

    private static IllegalArgumentException decimalRange(double min, double max, NumberFormatException cause) {
        return new IllegalArgumentException("Erwartet wird eine Dezimalzahl mit Punkt oder Komma von "
                + min + " bis " + max + ".", cause);
    }

    private static Set<String> changedValues(Snapshot oldValue, Snapshot newValue) {
        Set<String> changed = new LinkedHashSet<>();
        if (oldValue.refreshIntervalMinutes() != newValue.refreshIntervalMinutes()) changed.add("refresh-interval-minutes");
        if (oldValue.speedQueue().enabled() != newValue.speedQueue().enabled()) changed.add("speed-queue.enabled");
        if (oldValue.speedQueue().intervalMinutes() != newValue.speedQueue().intervalMinutes()) {
            changed.add("speed-queue.interval-minutes");
        }
        if (oldValue.quietHours().enabled() != newValue.quietHours().enabled()) changed.add("quiet-hours.enabled");
        if (!oldValue.quietHours().start().equals(newValue.quietHours().start())) changed.add("quiet-hours.start");
        if (!oldValue.quietHours().end().equals(newValue.quietHours().end())) changed.add("quiet-hours.end");
        if (oldValue.selection().newImagesFirst() != newValue.selection().newImagesFirst()) {
            changed.add("selection.new-images-first");
        }
        if (oldValue.selection().recency().enabled() != newValue.selection().recency().enabled()) {
            changed.add("selection.recency.enabled");
        }
        if (oldValue.selection().recency().recentPoolSize() != newValue.selection().recency().recentPoolSize()) {
            changed.add("selection.recency.recent-pool-size");
        }
        if (oldValue.selection().recency().recentWeightPercent()
                != newValue.selection().recency().recentWeightPercent()) {
            changed.add("selection.recency.recent-weight-percent");
        }
        if (oldValue.processing().sCurveStrength() != newValue.processing().sCurveStrength()) {
            changed.add("processing.s-curve-strength");
        }
        if (oldValue.processing().colorBoost() != newValue.processing().colorBoost()) changed.add("processing.color-boost");
        if (oldValue.processing().autocontrastCutoff() != newValue.processing().autocontrastCutoff()) {
            changed.add("processing.autocontrast-cutoff");
        }
        if (oldValue.processing().sharpness() != newValue.processing().sharpness()) changed.add("processing.sharpness");
        if (oldValue.processing().ditherStrength() != newValue.processing().ditherStrength()) {
            changed.add("processing.dither-strength");
        }
        return Set.copyOf(changed);
    }
}
