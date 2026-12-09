package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline.ProcessedFrame;
import dev.fischmann.vogelframe.model.FrameState;
import dev.fischmann.vogelframe.model.FrameState.FrameMeta;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteFolder;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class FrameManagerService {

    public record StatusSnapshot(
            FrameMeta meta,
            String etag,
            String clientLastSeen,
            boolean synced
    ) {
    }

    public record FramePayload(byte[] devicePng, String etag) {
    }

    private record FolderContent(RemoteFolder folder, List<RemoteImage> images) {
    }

    private static final Logger log = LoggerFactory.getLogger(FrameManagerService.class);
    private static final DateTimeFormatter TS_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final FrameProperties props;
    private final NextcloudWebDavClient webdav;
    private final Spectra6ImagePipeline pipeline;
    private final ObjectMapper objectMapper;
    private final ReentrantLock lock = new ReentrantLock();
    private final Random random = new Random();

    private final Path statePath;
    private final Path currentDir;

    private FrameState state = new FrameState();
    private ProcessedFrame currentFrame;
    private String clientLastSeen;
    private String clientLastEtag;

    public FrameManagerService(
            FrameProperties props,
            NextcloudWebDavClient webdav,
            Spectra6ImagePipeline pipeline,
            ObjectMapper objectMapper
    ) {
        this.props = props;
        this.webdav = webdav;
        this.pipeline = pipeline;
        this.objectMapper = objectMapper;
        Path dataDir = Path.of(props.dataDir());
        this.statePath = dataDir.resolve("state.json");
        this.currentDir = dataDir.resolve("current");
    }

    @PostConstruct
    void init() {
        loadState();
        loadPersistedImages();
    }

    @Scheduled(fixedDelayString = "${vogel-frame.poll-interval-ms}", initialDelay = 2000)
    public void scheduledPoll() {
        try {
            runCycle(false);
        } catch (Exception exc) {
            log.error("Fehler im Poll-Zyklus", exc);
        }
    }

    public boolean runCycle(boolean force) throws IOException, InterruptedException {
        lock.lock();
        try {
            if (!force && currentFrame != null && props.quietHours().isActiveNow()) {
                log.info("Nachtruhe aktiv – aktueller Frame bleibt unverändert.");
                return false;
            }

            long nowSec = Instant.now().getEpochSecond();
            long elapsed = nowSec - state.getLastRefreshEpochSec();
            if (!force && currentFrame != null && elapsed < props.minRefreshCooldownSeconds()) {
                return false;
            }

            List<RemoteFolder> folders = webdav.listFolders(props.defaultWeight());
            if (folders.isEmpty()) {
                log.warn("Keine aktiven Ordner in Nextcloud gefunden.");
                return false;
            }

            List<FolderContent> scanned = new ArrayList<>();
            for (RemoteFolder folder : folders) {
                scanned.add(new FolderContent(folder, webdav.listImages(folder)));
            }

            String summary = scanned.stream()
                    .map(fc -> fc.folder().name() + " (" + fc.images().size() + ")")
                    .collect(Collectors.joining(", "));

            List<FolderContent> nonEmpty = scanned.stream()
                    .filter(fc -> !fc.images().isEmpty())
                    .toList();

            if (nonEmpty.isEmpty()) {
                log.warn("Poll OK: {} | Alle Ordner leer.", summary);
                return false;
            }

            RemoteImage chosen = null;
            String reason = "waiting";
            List<String> updatedPriorityUids = null;

            // 1. Priority-Check (neue Dateien im Priority-Ordner)
            String prioRegex = props.priorityFolderRegex();
            if (prioRegex != null && !prioRegex.isBlank()) {
                Pattern prioPattern = Pattern.compile(prioRegex);
                List<RemoteImage> prioImages = nonEmpty.stream()
                        .filter(fc -> prioPattern.matcher(fc.folder().name()).find())
                        .flatMap(fc -> fc.images().stream())
                        .toList();
                List<String> currentPrioUids = prioImages.stream().map(RemoteImage::uid).toList();
                List<String> knownPrio = state.getKnownPriorityUids();

                if (knownPrio == null) {
                    state.setKnownPriorityUids(new ArrayList<>(currentPrioUids));
                    saveState();
                    log.info("Priority-Baseline initialisiert ({} vorhandene Bilder).", currentPrioUids.size());
                } else {
                    Set<String> knownSet = new HashSet<>(knownPrio);
                    List<RemoteImage> newCandidates = prioImages.stream()
                            .filter(img -> !knownSet.contains(img.uid()))
                            .sorted(Comparator.comparing(RemoteImage::lastModified).reversed())
                            .toList();
                    if (!newCandidates.isEmpty()) {
                        chosen = newCandidates.getFirst();
                        reason = "priority";
                        updatedPriorityUids = currentPrioUids;
                    } else if (!new HashSet<>(currentPrioUids).equals(knownSet)) {
                        state.setKnownPriorityUids(new ArrayList<>(currentPrioUids));
                        saveState();
                    }
                }
            }

            // 2. Reguläre Rotation
            long refreshSec = props.refreshIntervalMinutes() * 60L;
            boolean needRegular = force || currentFrame == null || elapsed >= refreshSec;
            if (chosen == null && needRegular) {
                FolderContent pickedFolder = pickWeightedFolder(nonEmpty);
                chosen = pickUnseenImage(pickedFolder);
                reason = force ? "manual" : "rotation";
            }

            if (chosen == null) {
                long remainingMin = Math.max(1, (refreshSec - elapsed + 59) / 60);
                log.info("Poll OK: {} | Nächster Wechsel in ~{} Min.", summary, remainingMin);
                return false;
            }

            if (chosen.uid().equals(state.getLastUid()) && currentFrame != null && !force) {
                log.info("Bild '{}' ist bereits aktiv – überspringe.", chosen.name());
                state.setLastRefreshEpochSec(nowSec);
                saveState();
                return false;
            }

            long t0 = System.nanoTime();
            byte[] rawBytes = webdav.downloadImage(chosen);
            ProcessedFrame rendered = pipeline.process(rawBytes, props.processing());
            long renderMs = (System.nanoTime() - t0) / 1_000_000;

            String etag = computeEtag(rendered.devicePng());
            currentFrame = rendered;
            persistImages(rendered);

            state.setLastRefreshEpochSec(nowSec);
            state.setLastUid(chosen.uid());
            state.setCurrentEtag(etag);
            state.setCurrentMeta(new FrameMeta(
                    chosen.folderName(),
                    chosen.name(),
                    reason,
                    LocalDateTime.now().format(TS_FORMAT),
                    renderMs
            ));

            List<String> folderHist = state.getHistory().computeIfAbsent(chosen.folderName(), _ -> new ArrayList<>());
            if (!folderHist.contains(chosen.uid())) {
                folderHist.add(chosen.uid());
            }
            if (updatedPriorityUids != null) {
                state.setKnownPriorityUids(new ArrayList<>(updatedPriorityUids));
            }
            saveState();

            log.info(
                    "Neuer Frame gerendert [{}]: {}/{} in {} ms (ETag={}, {} KB)",
                    reason, chosen.folderName(), chosen.name(), renderMs, etag, rendered.devicePng().length / 1024
            );
            return true;
        } finally {
            lock.unlock();
        }
    }

    public FramePayload getCurrentFrameForClient(String clientIfNoneMatch) {
        lock.lock();
        try {
            clientLastSeen = LocalDateTime.now().format(TS_FORMAT);
            clientLastEtag = clientIfNoneMatch;
            if (currentFrame == null || state.getCurrentEtag() == null) {
                return null;
            }
            return new FramePayload(currentFrame.devicePng(), state.getCurrentEtag());
        } finally {
            lock.unlock();
        }
    }

    public byte[] getPreviewImage(String kind) {
        lock.lock();
        try {
            if (currentFrame == null) {
                return null;
            }
            return switch (kind) {
                case "original" -> currentFrame.originalJpg();
                case "simulated" -> currentFrame.simulatedPng();
                case "device" -> currentFrame.devicePng();
                default -> null;
            };
        } finally {
            lock.unlock();
        }
    }

    public StatusSnapshot getStatusSnapshot() {
        lock.lock();
        try {
            String etag = state.getCurrentEtag();
            boolean synced = etag != null && etag.equals(clientLastEtag);
            return new StatusSnapshot(
                    state.getCurrentMeta(),
                    etag != null ? etag : "-",
                    clientLastSeen != null ? clientLastSeen : "noch kein Poll",
                    synced
            );
        } finally {
            lock.unlock();
        }
    }

    private FolderContent pickWeightedFolder(List<FolderContent> folders) {
        int totalWeight = folders.stream().mapToInt(fc -> fc.folder().weight()).sum();
        int roll = random.nextInt(totalWeight);
        int cumulative = 0;
        for (FolderContent fc : folders) {
            cumulative += fc.folder().weight();
            if (roll < cumulative) {
                return fc;
            }
        }
        return folders.getLast();
    }

    private RemoteImage pickUnseenImage(FolderContent fc) {
        Map<String, List<String>> history = state.getHistory();
        Set<String> seen = new HashSet<>(history.getOrDefault(fc.folder().name(), List.of()));
        List<RemoteImage> unseen = fc.images().stream()
                .filter(img -> !seen.contains(img.uid()))
                .toList();

        if (unseen.isEmpty()) {
            history.put(fc.folder().name(), new ArrayList<>());
            unseen = fc.images().stream()
                    .filter(img -> !img.uid().equals(state.getLastUid()))
                    .toList();
            if (unseen.isEmpty()) {
                unseen = fc.images();
            }
        }
        return unseen.get(random.nextInt(unseen.size()));
    }

    private void loadState() {
        if (!Files.exists(statePath)) {
            return;
        }
        try {
            state = objectMapper.readValue(statePath.toFile(), FrameState.class);
        } catch (Exception exc) {
            log.warn("state.json unlesbar ({}) – starte mit leerem Zustand.", exc.getMessage());
            state = new FrameState();
        }
    }

    private void saveState() throws IOException {
        Files.createDirectories(statePath.getParent());
        Path tmp = statePath.resolveSibling("state.json.tmp");
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), state);
        Files.move(tmp, statePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void loadPersistedImages() {
        Path dev = currentDir.resolve("device.png");
        Path sim = currentDir.resolve("simulated.png");
        Path orig = currentDir.resolve("original.jpg");
        if (Files.exists(dev) && Files.exists(sim) && Files.exists(orig)) {
            try {
                currentFrame = new ProcessedFrame(
                        Files.readAllBytes(dev),
                        Files.readAllBytes(sim),
                        Files.readAllBytes(orig)
                );
                log.info("Persistierten Frame aus {} geladen (ETag={}).", currentDir, state.getCurrentEtag());
            } catch (IOException exc) {
                log.warn("Konnte persistierte Bilder nicht laden: {}", exc.getMessage());
            }
        }
    }

    private void persistImages(ProcessedFrame frame) throws IOException {
        Files.createDirectories(currentDir);
        Files.write(currentDir.resolve("device.png"), frame.devicePng());
        Files.write(currentDir.resolve("simulated.png"), frame.simulatedPng());
        Files.write(currentDir.resolve("original.jpg"), frame.originalJpg());
    }

    private static String computeEtag(byte[] content) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(content);
            return "\"" + HexFormat.of().formatHex(hash).substring(0, 20) + "\"";
        } catch (Exception exc) {
            throw new IllegalStateException(exc);
        }
    }
}