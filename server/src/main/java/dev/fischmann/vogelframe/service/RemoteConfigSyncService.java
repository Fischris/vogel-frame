package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.service.EffectiveConfigService.ApplyResult;
import dev.fischmann.vogelframe.service.EffectiveConfigService.ConfigWarning;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteConfigFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

@Service
public class RemoteConfigSyncService {
    private static final Logger log = LoggerFactory.getLogger(RemoteConfigSyncService.class);
    private static final DateTimeFormatter CHECKED_AT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss");

    private final FrameProperties properties;
    private final NextcloudWebDavClient webdav;
    private final EffectiveConfigService effectiveConfig;
    private String etag;
    private String lastModified;
    private String lastConfigContent;
    private boolean remoteFileKnown;
    private boolean remoteFileExists;
    private boolean successfulSync;
    private boolean feedbackStateHandled;
    private List<ConfigWarning> lastWarnings = List.of();
    private List<ConfigWarning> lastSuccessfullyHandledWarnings;

    public RemoteConfigSyncService(
            FrameProperties properties,
            NextcloudWebDavClient webdav,
            EffectiveConfigService effectiveConfig
    ) {
        this.properties = properties;
        this.webdav = webdav;
        this.effectiveConfig = effectiveConfig;
    }

    public synchronized boolean sync() {
        FrameProperties.RemoteConfig remote = properties.remoteConfig();
        if (!remote.enabled()) {
            return false;
        }
        EffectiveConfigService.Snapshot before = effectiveConfig.current();

        RemoteConfigFile file;
        try {
            file = webdav.fetchRemoteConfig(remote.folder(), remote.filename(), etag, lastModified);
        } catch (IOException exc) {
            log.warn("Remote-Konfiguration konnte nicht synchronisiert werden; zuletzt gültige Einstellungen bleiben aktiv: {}",
                    exc.getMessage());
            return processingChanged(before);
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            log.warn("Synchronisation der Remote-Konfiguration wurde unterbrochen; zuletzt gültige Einstellungen bleiben aktiv.");
            return processingChanged(before);
        }

        boolean evaluated = false;
        ApplyResult result = null;
        if (!file.exists()) {
            boolean hadRemoteFile = remoteFileKnown && remoteFileExists;
            etag = null;
            lastModified = null;
            remoteFileKnown = true;
            remoteFileExists = false;
            lastConfigContent = null;
            if (!successfulSync || hadRemoteFile) {
                result = effectiveConfig.applyRemoteConfig("");
                evaluated = true;
            }
            if (remote.createDefaultIfMissing()) {
                try {
                    boolean created = webdav.createRemoteConfigIfMissing(remote.folder(), remote.filename(),
                            effectiveConfig.defaultTemplate().getBytes(StandardCharsets.UTF_8));
                    if (created) {
                        log.info("Remote-Konfigurationsvorlage unter {}/{} wurde angelegt.",
                                remote.folder(), remote.filename());
                    }
                } catch (IOException exc) {
                    log.warn("Remote-Konfigurationsvorlage konnte nicht angelegt werden: {}", exc.getMessage());
                } catch (InterruptedException exc) {
                    Thread.currentThread().interrupt();
                    log.warn("Anlegen der Remote-Konfigurationsvorlage wurde unterbrochen.");
                }
            }
        } else if (file.changed()) {
            String content = new String(file.content(), StandardCharsets.UTF_8);
            etag = file.etag();
            lastModified = file.lastModified();
            if (!remoteFileKnown || !remoteFileExists || !content.equals(lastConfigContent)) {
                result = effectiveConfig.applyRemoteConfig(content);
                evaluated = true;
            }
            remoteFileKnown = true;
            remoteFileExists = true;
            lastConfigContent = content;
        } else {
            remoteFileKnown = true;
            remoteFileExists = true;
        }

        successfulSync = true;
        List<ConfigWarning> warnings = evaluated ? result.warnings() : lastWarnings;
        updateFeedbackFile(remote, warnings);
        if (evaluated) {
            lastWarnings = warnings;
        }
        return processingChanged(before);
    }

    private boolean processingChanged(EffectiveConfigService.Snapshot before) {
        return !before.processing().equals(effectiveConfig.current().processing());
    }

    private void updateFeedbackFile(
            FrameProperties.RemoteConfig remote,
            List<ConfigWarning> warnings
    ) {
        boolean shouldWrite = !warnings.isEmpty()
                && (!feedbackStateHandled || !sameWarnings(warnings, lastSuccessfullyHandledWarnings));
        boolean shouldDelete = warnings.isEmpty()
                && (!feedbackStateHandled
                || (lastSuccessfullyHandledWarnings != null && !lastSuccessfullyHandledWarnings.isEmpty()));
        if (!shouldWrite && !shouldDelete) {
            return;
        }
        try {
            if (shouldWrite) {
                webdav.writeRemoteConfigFile(remote.folder(), remote.errorFilename(),
                        formatFeedback(warnings).getBytes(StandardCharsets.UTF_8));
                lastSuccessfullyHandledWarnings = List.copyOf(warnings);
            } else {
                webdav.deleteRemoteConfigFile(remote.folder(), remote.errorFilename());
                lastSuccessfullyHandledWarnings = List.of();
            }
            feedbackStateHandled = true;
        } catch (IOException exc) {
            log.warn("Fehlerrückmeldung in Nextcloud konnte nicht {} werden: {}",
                    shouldWrite ? "geschrieben" : "gelöscht", exc.getMessage());
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            log.warn("Übertragung der Fehlerrückmeldung in Nextcloud wurde unterbrochen.");
        }
    }

    private boolean sameWarnings(List<ConfigWarning> first, List<ConfigWarning> second) {
        if (second == null || first.size() != second.size()) {
            return false;
        }
        for (int i = 0; i < first.size(); i++) {
            ConfigWarning left = first.get(i);
            ConfigWarning right = second.get(i);
            if (left.lineNumber() != right.lineNumber()
                    || !left.key().equals(right.key())
                    || !java.util.Objects.equals(left.originalLine(), right.originalLine())
                    || !left.inputValue().equals(right.inputValue())
                    || !left.reason().equals(right.reason())
                    || !left.fallbackValue().equals(right.fallbackValue())) {
                return false;
            }
        }
        return true;
    }

    private String formatFeedback(List<ConfigWarning> warnings) {
        int displayedWarnings = Math.min(warnings.size(), 50);
        StringBuilder text = new StringBuilder()
                .append("Fehler in der Bilderrahmen-Konfiguration\n")
                .append("Letzte Prüfung: ")
                .append(LocalDateTime.now(properties.timezone()).format(CHECKED_AT))
                .append("\n\n")
                .append("Alle übrigen gültigen Einstellungen wurden übernommen. Nur für die unten genannten ")
                .append("fehlerhaften Zeilen wird der Standardwert aus application.yaml verwendet.\n\n")
                .append("Gefundene Probleme:\n");
        for (int i = 0; i < displayedWarnings; i++) {
            ConfigWarning warning = warnings.get(i);
            text.append(i + 1).append(". Zeile ").append(warning.lineNumber())
                    .append(" – Einstellung „")
                    .append(sanitizeUserText(warning.key().isBlank() ? "nicht erkannt" : warning.key()))
                    .append("“\n")
                    .append("   Eingabe: „").append(sanitizeUserText(warning.inputValue())).append("“\n")
                    .append("   Problem: ").append(warning.reason()).append('\n')
                    .append("   Verwendeter Standardwert: ")
                    .append(sanitizeUserText(warning.fallbackValue())).append('\n');
            if (warning.reason().startsWith("Das Format muss")) {
                text.append("   Originalzeile: ").append(sanitizeUserText(warning.originalLine())).append('\n');
            }
            text.append('\n');
        }
        if (warnings.size() > displayedWarnings) {
            text.append("Es werden nur die ersten 50 von ").append(warnings.size())
                    .append(" Problemen angezeigt. Bitte prüfen Sie auch die weiteren Zeilen in config.txt.\n\n");
        }
        return text.append("Korrigieren Sie die genannten Zeilen in config.txt. Sobald keine Fehler mehr ")
                .append("vorliegen, wird diese Meldungsdatei automatisch gelöscht.\n")
                .toString();
    }

    private static String sanitizeUserText(String value) {
        StringBuilder safe = new StringBuilder(Math.min(value.length(), 120));
        int remaining = 119;
        boolean truncated = false;
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (Character.isISOControl(codePoint)) {
                continue;
            }
            if (remaining == 0) {
                truncated = true;
                break;
            }
            safe.appendCodePoint(codePoint);
            remaining--;
        }
        if (truncated) {
            safe.append('…');
        }
        return safe.toString();
    }
}
