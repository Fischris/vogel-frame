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
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final long MAX_STATE_BYTES = 32 * 1024 * 1024;
    private static final long MAX_PERSISTED_IMAGE_BYTES = 10 * 1024 * 1024;
    private static final int MAX_TOTAL_IMAGES = 10_000;

    private final FrameProperties props;
    private final NextcloudWebDavClient webdav;
    private final Spectra6ImagePipeline pipeline;
    private final InboxFileImporter inboxFileImporter;
    private final ObjectMapper objectMapper;
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicBoolean cycleRunning = new AtomicBoolean();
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
            InboxFileImporter inboxFileImporter,
            ObjectMapper objectMapper
    ) {
        this.props = props;
        this.webdav = webdav;
        this.pipeline = pipeline;
        this.inboxFileImporter = inboxFileImporter;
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
        if (!cycleRunning.compareAndSet(false, true)) {
            log.info("Poll-Zyklus läuft bereits; weiterer Aufruf wird übersprungen.");
            return false;
        }
        try {
            inboxFileImporter.importAvailableFiles();
            FrameState cycleState;
            ProcessedFrame previousFrame;
            FrameState publishedState;
            lock.lock();
            try {
                publishedState = state;
                previousFrame = currentFrame;
            } finally {
                lock.unlock();
            }
            cycleState = publishedState.copy();

            if (!force && previousFrame != null && props.quietHours().isActiveNow()) {
                log.info("Nachtruhe aktiv – aktueller Frame bleibt unverändert.");
                return false;
            }

            long nowSec = Instant.now().getEpochSecond();
            long elapsed = nowSec - cycleState.getLastRefreshEpochSec();
            if (!force && previousFrame != null && elapsed < props.minRefreshCooldownSeconds()) {
                return false;
            }

            List<RemoteFolder> folders = webdav.listFolders(props.defaultWeight());
            if (folders.isEmpty()) {
                log.warn("Keine aktiven Ordner in Nextcloud gefunden.");
                return false;
            }

            List<FolderContent> scanned = new ArrayList<>();
            int totalImages = 0;
            for (RemoteFolder folder : folders) {
                List<RemoteImage> images = webdav.listImages(folder, MAX_TOTAL_IMAGES - totalImages);
                totalImages += images.size();
                scanned.add(new FolderContent(folder, images));
            }
            pruneHistory(cycleState, scanned);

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
                List<String> knownPrio = cycleState.getKnownPriorityUids();

                if (knownPrio == null) {
                    cycleState.setKnownPriorityUids(new ArrayList<>(currentPrioUids));
                    saveAndPublishState(cycleState, previousFrame);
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
                        cycleState.setKnownPriorityUids(new ArrayList<>(currentPrioUids));
                        saveAndPublishState(cycleState, previousFrame);
                    }
                }
            }

            // 2. Reguläre Rotation
            long refreshSec = props.refreshIntervalMinutes() * 60L;
            boolean needRegular = force || previousFrame == null || elapsed >= refreshSec;
            if (chosen == null && needRegular) {
                FolderContent pickedFolder = pickWeightedFolder(nonEmpty);
                chosen = pickUnseenImage(pickedFolder, cycleState);
                reason = force ? "manual" : "rotation";
            }

            if (chosen == null) {
                long remainingMin = Math.max(1, (refreshSec - elapsed + 59) / 60);
                log.info("Poll OK: {} | Nächster Wechsel in ~{} Min.", summary, remainingMin);
                return false;
            }

            if (chosen.uid().equals(cycleState.getLastUid()) && previousFrame != null && !force) {
                log.info("Bild '{}' ist bereits aktiv – überspringe.", chosen.name());
                cycleState.setLastRefreshEpochSec(nowSec);
                saveAndPublishState(cycleState, previousFrame);
                return false;
            }

            long t0 = System.nanoTime();
            byte[] rawBytes = webdav.downloadImage(chosen);
            ProcessedFrame rendered = pipeline.process(rawBytes, props.processing());
            long renderMs = (System.nanoTime() - t0) / 1_000_000;

            String etag = computeEtag(rendered.devicePng());
            String previousVersion = cycleState.getCurrentFrameVersion();
            String newVersion = persistImages(rendered);

            cycleState.setLastRefreshEpochSec(nowSec);
            cycleState.setLastUid(chosen.uid());
            cycleState.setCurrentEtag(etag);
            cycleState.setCurrentFrameVersion(newVersion);
            cycleState.setCurrentMeta(new FrameMeta(
                    chosen.folderName(),
                    chosen.name(),
                    reason,
                    LocalDateTime.now().format(TS_FORMAT),
                    renderMs
            ));

            List<String> folderHist = cycleState.getHistory().computeIfAbsent(chosen.folderName(), _ -> new ArrayList<>());
            if (!folderHist.contains(chosen.uid())) {
                folderHist.add(chosen.uid());
            }
            if (updatedPriorityUids != null) {
                cycleState.setKnownPriorityUids(new ArrayList<>(updatedPriorityUids));
            }
            try {
                saveAndPublishState(cycleState, rendered);
            } catch (IOException exc) {
                deleteFrameDirectory(newVersion);
                throw exc;
            }
            if (previousVersion != null && !previousVersion.equals(newVersion)) {
                deleteFrameDirectory(previousVersion);
            }

            log.info(
                    "Neuer Frame gerendert [{}]: {}/{} in {} ms (ETag={}, {} KB)",
                    reason, chosen.folderName(), chosen.name(), renderMs, etag, rendered.devicePng().length / 1024
            );
            return true;
        } finally {
            cycleRunning.set(false);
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

    private RemoteImage pickUnseenImage(FolderContent fc, FrameState cycleState) {
        Map<String, List<String>> history = cycleState.getHistory();
        Set<String> seen = new HashSet<>(history.getOrDefault(fc.folder().name(), List.of()));
        List<RemoteImage> unseen = fc.images().stream()
                .filter(img -> !seen.contains(img.uid()))
                .toList();

        if (unseen.isEmpty()) {
            history.put(fc.folder().name(), new ArrayList<>());
            unseen = fc.images().stream()
                    .filter(img -> !img.uid().equals(cycleState.getLastUid()))
                    .toList();
            if (unseen.isEmpty()) {
                unseen = fc.images();
            }
        }
        return unseen.get(random.nextInt(unseen.size()));
    }

    private static void pruneHistory(FrameState cycleState, List<FolderContent> scanned) {
        Map<String, List<String>> history = cycleState.getHistory();
        Set<String> activeFolders = new HashSet<>();
        for (FolderContent folderContent : scanned) {
            String folderName = folderContent.folder().name();
            activeFolders.add(folderName);
            List<String> folderHistory = history.get(folderName);
            if (folderHistory != null) {
                Set<String> currentUids = folderContent.images().stream()
                        .map(RemoteImage::uid)
                        .collect(Collectors.toSet());
                folderHistory.retainAll(currentUids);
            }
        }
        history.keySet().retainAll(activeFolders);
    }

    private void loadState() {
        if (!Files.exists(statePath)) {
            return;
        }
        try {
            byte[] stateBytes = readBoundedFile(statePath, MAX_STATE_BYTES);
            FrameState loaded = objectMapper.readValue(stateBytes, FrameState.class);
            if (loaded == null || loaded.getLastRefreshEpochSec() < 0) {
                throw new IOException("state.json enthält keinen gültigen Zustand.");
            }
            if (loaded.getCurrentFrameVersion() != null) {
                String version = UUID.fromString(loaded.getCurrentFrameVersion()).toString();
                if (!version.equals(loaded.getCurrentFrameVersion())) {
                    throw new IOException("Ungültige Frame-Version in state.json.");
                }
            }
            state = loaded.copy();
        } catch (Exception exc) {
            log.warn("state.json unlesbar ({}) – starte mit leerem Zustand.", exc.getMessage());
            state = new FrameState();
        }
    }

    private void saveAndPublishState(FrameState nextState, ProcessedFrame nextFrame) throws IOException {
        saveState(nextState);
        FrameState publishedState = nextState.copy();
        lock.lock();
        try {
            state = publishedState;
            currentFrame = nextFrame;
        } finally {
            lock.unlock();
        }
    }

    private void saveState(FrameState stateToSave) throws IOException {
        Files.createDirectories(statePath.getParent());
        Path tmp = statePath.resolveSibling("state.json.tmp");
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), stateToSave);
        if (Files.size(tmp) > MAX_STATE_BYTES) {
            Files.deleteIfExists(tmp);
            throw new IOException("state.json überschreitet das Größenlimit.");
        }
        Files.move(tmp, statePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void loadPersistedImages() {
        Path imageDir = currentDir;
        String version = state.getCurrentFrameVersion();
        if (version != null) {
            imageDir = currentDir.resolve("frame-" + version);
        }
        Path dev = imageDir.resolve("device.png");
        Path sim = imageDir.resolve("simulated.png");
        Path orig = imageDir.resolve("original.jpg");
        try {
            currentFrame = new ProcessedFrame(
                    readPersistedImage(dev),
                    readPersistedImage(sim),
                    readPersistedImage(orig)
            );
            log.info("Persistierten Frame aus {} geladen (ETag={}).", imageDir, state.getCurrentEtag());
        } catch (IOException exc) {
            log.warn("Konnte persistierte Bilder nicht laden: {}", exc.getMessage());
        }
    }

    private String persistImages(ProcessedFrame frame) throws IOException {
        Files.createDirectories(currentDir);
        String version = UUID.randomUUID().toString();
        Path stagingDir = currentDir.resolve(".tmp-" + version);
        Path versionDir = currentDir.resolve("frame-" + version);
        Files.createDirectory(stagingDir);
        try {
            Files.write(stagingDir.resolve("device.png"), frame.devicePng());
            Files.write(stagingDir.resolve("simulated.png"), frame.simulatedPng());
            Files.write(stagingDir.resolve("original.jpg"), frame.originalJpg());
            Files.move(stagingDir, versionDir, StandardCopyOption.ATOMIC_MOVE);
            return version;
        } catch (IOException exc) {
            deleteDirectoryContents(stagingDir);
            throw exc;
        }
    }

    private static byte[] readPersistedImage(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Persistierte Bilddatei fehlt oder ist kein reguläres File: " + path.getFileName());
        }
        byte[] image = readBoundedFile(path, MAX_PERSISTED_IMAGE_BYTES);
        if (image.length == 0) {
            throw new IOException("Persistierte Bilddatei hat eine ungültige Größe: " + path.getFileName());
        }
        return image;
    }

    private static byte[] readBoundedFile(Path path, long maxBytes) throws IOException {
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] content = input.readNBytes(Math.toIntExact(maxBytes) + 1);
            if (content.length > maxBytes) {
                throw new IOException("Datei überschreitet das Größenlimit: " + path.getFileName());
            }
            return content;
        }
    }

    private void deleteFrameDirectory(String version) {
        try {
            deleteDirectoryContents(currentDir.resolve("frame-" + version));
        } catch (IOException exc) {
            log.warn("Konnte alte Frame-Dateien nicht entfernen: {}", exc.getMessage());
        }
    }

    private static void deleteDirectoryContents(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.deleteIfExists(directory.resolve("device.png"));
        Files.deleteIfExists(directory.resolve("simulated.png"));
        Files.deleteIfExists(directory.resolve("original.jpg"));
        Files.deleteIfExists(directory);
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