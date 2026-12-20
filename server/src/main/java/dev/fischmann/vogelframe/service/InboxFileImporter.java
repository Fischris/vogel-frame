package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline.ImageValidationException;
import dev.fischmann.vogelframe.webdav.InboxWebDav;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.ImageDownloadTooLargeException;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class InboxFileImporter {

    private static final Logger log = LoggerFactory.getLogger(InboxFileImporter.class);
    private static final int MAX_REMEMBERED_FILES = 512;
    private static final int MAX_FILES_PER_CYCLE = 100;
    private static final int MAX_FILENAME_LENGTH = 120;
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter FILE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(BERLIN);
    private final FrameProperties.Inbox properties;
    private final InboxWebDav webdav;
    private final Spectra6ImagePipeline pipeline;
    private final Map<String, Boolean> invalidFiles = boundedCache();
    private final Map<String, Boolean> uploadedAwaitingDelete = boundedCache();

    public InboxFileImporter(
            FrameProperties properties,
            InboxWebDav webdav,
            Spectra6ImagePipeline pipeline
    ) {
        this.properties = properties.inbox();
        this.webdav = webdav;
        this.pipeline = pipeline;
    }

    public List<String> importAvailableFiles() {
        if (!properties.enabled()) {
            return List.of();
        }
        List<RemoteImage> files;
        try {
            files = webdav.listInboxFiles(properties.sourceFolder());
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            log.warn("Inbox-Import wurde unterbrochen; der reguläre Poll-Zyklus läuft weiter.");
            return List.of();
        } catch (IOException | RuntimeException exc) {
            log.warn("Inbox kann derzeit nicht gelesen werden; der reguläre Poll-Zyklus läuft weiter.", exc);
            return List.of();
        }

        List<String> importedPaths = new java.util.ArrayList<>();
        int maxFiles = Math.max(0, Math.min(properties.maxFilesPerCycle(), MAX_FILES_PER_CYCLE));
        int processed = 0;
        for (RemoteImage file : files) {
            if (!NextcloudWebDavClient.hasImageExtension(file.name())) {
                continue;
            }
            if (processed >= maxFiles) {
                break;
            }
            processed++;

            String key = fileKey(file);
            if (uploadedAwaitingDelete.containsKey(key)) {
                deleteAfterSuccessfulUpload(file, key);
                continue;
            }
            if (invalidFiles.containsKey(key)) {
                continue;
            }

            try {
                byte[] originalBytes = webdav.downloadImage(file);
                pipeline.validateImage(originalBytes);
                Instant importedAt = file.lastModified() == null ? Instant.now() : file.lastModified();
                String targetFilename = sanitizedTargetFilename(file.name(), importedAt);
                String importedPath = webdav.uploadInboxFile(
                        properties.targetFolderEndsWith(), targetFilename, originalBytes);
                importedPaths.add(importedPath);
                uploadedAwaitingDelete.put(key, Boolean.TRUE);
                deleteAfterSuccessfulUpload(file, key);
            } catch (ImageDownloadTooLargeException | ImageValidationException exc) {
                invalidFiles.put(key, Boolean.TRUE);
                log.warn("Inbox-Datei '{}' wird wegen ungültigem Format oder überschrittener Größe dauerhaft übersprungen.",
                        safeLogName(file.name()));
            } catch (InterruptedException exc) {
                Thread.currentThread().interrupt();
                log.warn("Inbox-Import für '{}' wurde unterbrochen; der reguläre Poll-Zyklus läuft weiter.",
                        safeLogName(file.name()));
                return List.copyOf(importedPaths);
            } catch (IOException | RuntimeException exc) {
                log.warn("Inbox-Datei '{}' konnte nicht importiert werden; sie wird im nächsten Zyklus erneut versucht.",
                        safeLogName(file.name()), exc);
            }
        }
        return List.copyOf(importedPaths);
    }

    private void deleteAfterSuccessfulUpload(RemoteImage file, String key) {
        try {
            webdav.deleteInboxFile(properties.sourceFolder(), file);
            uploadedAwaitingDelete.remove(key);
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            log.warn("Quelle '{}' wurde hochgeladen, konnte aber noch nicht aus der Inbox gelöscht werden.",
                    safeLogName(file.name()));
        } catch (IOException | RuntimeException exc) {
            log.warn("Quelle '{}' wurde hochgeladen, konnte aber noch nicht aus der Inbox gelöscht werden.",
                    safeLogName(file.name()), exc);
        }
    }

    public static String sanitizedTargetFilename(String remoteName, Instant timestamp) {
        String cleaned = remoteName == null ? "" : remoteName.replaceAll("[^A-Za-z0-9._-]", "_")
                .replaceAll("\\.{2,}", "_");
        int dot = cleaned.lastIndexOf('.');
        String extension = dot >= 0 ? cleaned.substring(dot).toLowerCase(Locale.ROOT) : "";
        if (!NextcloudWebDavClient.hasImageExtension(extension)) {
            throw new IllegalArgumentException("Nicht unterstützte Bilddateiendung.");
        }
        String base = dot > 0 ? cleaned.substring(0, dot) : "image";
        base = base.replaceAll("^[._-]+|[._-]+$", "");
        if (base.isBlank()) {
            base = "image";
        }
        String prefix = FILE_TIMESTAMP.format(timestamp) + "_";
        int maxBaseLength = MAX_FILENAME_LENGTH - prefix.length() - extension.length();
        if (base.length() > maxBaseLength) {
            base = base.substring(0, maxBaseLength);
        }
        return prefix + base + extension;
    }

    static String fileKey(RemoteImage file) {
        String version = file.etag() == null || file.etag().isBlank()
                ? String.valueOf(file.lastModified())
                : file.etag();
        return file.href() + "::" + version;
    }

    private static String safeLogName(String filename) {
        if (filename == null) {
            return "<unbekannt>";
        }
        String safe = filename.replaceAll("[^A-Za-z0-9._-]", "_").replaceAll("\\.{2,}", "_");
        return safe.length() > MAX_FILENAME_LENGTH ? safe.substring(0, MAX_FILENAME_LENGTH) : safe;
    }

    private static Map<String, Boolean> boundedCache() {
        return new LinkedHashMap<>(MAX_REMEMBERED_FILES, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > MAX_REMEMBERED_FILES;
            }
        };
    }
}
