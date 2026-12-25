package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline.ProcessedFrame;
import dev.fischmann.vogelframe.model.FrameState;
import dev.fischmann.vogelframe.model.FrameState.FrameMeta;
import dev.fischmann.vogelframe.model.SpeedQueueEntry;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteFolder;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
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
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final int MAX_TOTAL_IMAGES = 10_000;

    private final FrameProperties props;
    private final EffectiveConfigService effectiveConfig;
    private final RemoteConfigSyncService remoteConfigSync;
    private final NextcloudWebDavClient webdav;
    private final Spectra6ImagePipeline pipeline;
    private final InboxFileImporter inboxFileImporter;
    private final FrameStateStore stateStore;
    private final AtomicBoolean cycleRunning = new AtomicBoolean();
    private final Random random = new Random();
    private boolean pendingProcessingRerender;

    public FrameManagerService(
            FrameProperties props,
            NextcloudWebDavClient webdav,
            Spectra6ImagePipeline pipeline,
            InboxFileImporter inboxFileImporter,
            FrameStateStore stateStore,
            EffectiveConfigService effectiveConfig,
            RemoteConfigSyncService remoteConfigSync
    ) {
        this.props = props;
        this.effectiveConfig = effectiveConfig;
        this.remoteConfigSync = remoteConfigSync;
        this.webdav = webdav;
        this.pipeline = pipeline;
        this.inboxFileImporter = inboxFileImporter;
        this.stateStore = stateStore;
    }

    @PostConstruct
    void loadActiveFrameAtStartup() {
        stateStore.load();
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
            if (remoteConfigSync.sync()) {
                pendingProcessingRerender = true;
            }
            EffectiveConfigService.Snapshot config = effectiveConfig.current();
            List<String> importedPaths = inboxFileImporter.importAvailableFiles();
            stateStore.enqueueImportedImages(importedPaths);
            FrameStateStore.Snapshot snapshot = stateStore.load();
            ProcessedFrame previousFrame = snapshot.frame();
            FrameState cycleState = snapshot.state().copy();

            long nowSec = Instant.now().getEpochSecond();
            long elapsed = nowSec - cycleState.getLastRefreshEpochSec();

            List<RemoteFolder> folders = webdav.listFolders(props.defaultWeight());
            if (folders.isEmpty()) {
                log.warn("Keine aktiven Ordner in Nextcloud gefunden.");
                if (cycleState.isSpeedQueue()
                        && Instant.now().getEpochSecond() - cycleState.getLastRefreshEpochSec()
                        >= config.speedQueue().intervalMinutes() * 60L) {
                    stateStore.markQueueDone(cycleState.getCurrentSourceKey());
                    cycleState.setSpeedQueue(false);
                }
                saveAndPublishState(cycleState, previousFrame);
                return false;
            }

            List<FolderContent> scanned = new ArrayList<>();
            int totalImages = 0;
            for (RemoteFolder folder : folders) {
                List<RemoteImage> images = webdav.listImages(folder, MAX_TOTAL_IMAGES - totalImages);
                totalImages += images.size();
                scanned.add(new FolderContent(folder, images));
            }
            Map<String, List<RemoteImage>> imagesByFolder = new java.util.HashMap<>();
            for (FolderContent folderContent : scanned) {
                imagesByFolder.put(folderContent.folder().name(), folderContent.images());
            }
            stateStore.syncMediaCatalog(folders, imagesByFolder);
            Set<String> currentKeys = imagesByFolder.values().stream()
                    .flatMap(List::stream)
                    .map(RemoteImage::href)
                    .collect(Collectors.toSet());
            stateStore.cancelMissingQueueEntries(currentKeys);
            stateStore.hydrateRotationHistory(cycleState, imagesByFolder);
            FrameSelection.synchronizeImages(cycleState, imagesByFolder);

            String summary = scanned.stream()
                    .map(fc -> fc.folder().name() + " (" + fc.images().size() + ")")
                    .collect(Collectors.joining(", "));

            List<FolderContent> nonEmpty = scanned.stream()
                    .filter(fc -> !fc.images().isEmpty())
                    .toList();
            nowSec = Instant.now().getEpochSecond();
            elapsed = previousFrame == null ? 0 : nowSec - cycleState.getLastRefreshEpochSec();

            if (pendingProcessingRerender && previousFrame != null) {
                RemoteImage activeImage = imagesByFolder.values().stream().flatMap(List::stream)
                        .filter(image -> image.href().equals(cycleState.getCurrentSourceKey()))
                        .findFirst().orElse(null);
                if (activeImage != null) {
                    long renderStart = System.nanoTime();
                    ProcessedFrame updatedFrame = pipeline.process(webdav.downloadImage(activeImage), config.processing());
                    long renderMs = (System.nanoTime() - renderStart) / 1_000_000;
                    cycleState.setCurrentEtag(computeEtag(updatedFrame.devicePng()));
                    FrameMeta previousMeta = cycleState.getCurrentMeta();
                    if (previousMeta != null) {
                        cycleState.setCurrentMeta(new FrameMeta(previousMeta.folder(), previousMeta.filename(),
                                previousMeta.reason(), previousMeta.renderedAt(), renderMs));
                    }
                    saveAndPublishState(cycleState, updatedFrame);
                    previousFrame = updatedFrame;
                    pendingProcessingRerender = false;
                }
            }

            if (nonEmpty.isEmpty()) {
                log.warn("Poll OK: {} | Alle Ordner leer.", summary);
                if (cycleState.isSpeedQueue()
                        && elapsed >= config.speedQueue().intervalMinutes() * 60L) {
                    stateStore.markQueueDone(cycleState.getCurrentSourceKey());
                    cycleState.setSpeedQueue(false);
                }
                saveAndPublishState(cycleState, previousFrame);
                return false;
            }

            RemoteImage chosen = null;
            String reason = "waiting";
            String selectionPath = "waiting";
            SpeedQueueEntry queueToDisplay = null;
            String queueToFinish = null;
            boolean previousWasSpeedQueue = cycleState.isSpeedQueue();
            String previousSourceKey = cycleState.getCurrentSourceKey();
            long refreshSec = config.refreshIntervalMinutes() * 60L;
            long speedIntervalSec = config.speedQueue().intervalMinutes() * 60L;
            boolean cooldownElapsed = previousFrame == null
                    || elapsed >= props.minRefreshCooldownSeconds();
            boolean speedQueueExpired = previousWasSpeedQueue
                    && (!config.speedQueue().enabled() || elapsed >= speedIntervalSec);
            if (previousWasSpeedQueue && !speedQueueExpired) {
                saveAndPublishState(cycleState, previousFrame);
                return false;
            }
            if (speedQueueExpired) {
                queueToFinish = cycleState.getCurrentSourceKey();
            }

            List<FrameSelection.FolderCandidates> regularCandidates = nonEmpty.stream()
                    .map(folder -> new FrameSelection.FolderCandidates(folder.folder(), folder.images()))
                    .toList();

            if (config.speedQueue().enabled()
                    && (previousFrame == null || !previousWasSpeedQueue || speedQueueExpired)
                    && (previousFrame == null || cooldownElapsed || previousWasSpeedQueue)) {
                SpeedQueueEntry pending;
                while ((pending = stateStore.nextPendingQueueEntry()) != null) {
                    String pendingSourceKey = pending.getSourceKey();
                    RemoteImage candidate = imagesByFolder.values().stream().flatMap(List::stream)
                            .filter(image -> image.href().equals(pendingSourceKey))
                            .findFirst().orElse(null);
                    if (candidate == null) {
                        stateStore.cancelMissingQueueEntries(currentKeys);
                        continue;
                    }
                    chosen = candidate;
                    queueToDisplay = pending;
                    reason = "speed_queue";
                    selectionPath = "speed_queue";
                    break;
                }
            }

            boolean quietHoursActive = !force && previousFrame != null
                    && config.quietHours().isActiveNow(props.timezone());
            if (chosen == null && quietHoursActive) {
                if (speedQueueExpired && queueToFinish != null) {
                    stateStore.markQueueDone(queueToFinish);
                    cycleState.setSpeedQueue(false);
                    saveAndPublishState(cycleState, previousFrame);
                }
                log.info("Nachtruhe aktiv – reguläre Rotation bleibt unverändert.");
                return false;
            }

            String prioRegex = props.priorityFolderRegex();
            if (chosen == null && !speedQueueExpired) {
                Pattern prioPattern = prioRegex == null || prioRegex.isBlank() ? null : Pattern.compile(prioRegex);
                List<RemoteImage> prioritizedImages = nonEmpty.stream()
                        .filter(fc -> config.selection().newImagesFirst()
                                || (prioPattern != null && prioPattern.matcher(fc.folder().name()).find()))
                        .flatMap(fc -> fc.images().stream())
                        .toList();
                Set<String> newSources = prioritizedImages.isEmpty() ? Set.of()
                        : stateStore.findNewPrioritySources(prioritizedImages.stream().map(RemoteImage::href).toList());
                List<RemoteImage> newCandidates = prioritizedImages.stream()
                        .filter(img -> newSources.contains(img.href()))
                        .sorted(Comparator.comparing(
                                (RemoteImage image) -> image.lastModified() == null ? Instant.EPOCH : image.lastModified())
                                .reversed())
                        .toList();
                if (!newCandidates.isEmpty()) {
                    chosen = newCandidates.getFirst();
                    reason = "priority";
                    selectionPath = "priority";
                }
            }

            boolean needRegular = force || speedQueueExpired || previousFrame == null
                    || (cooldownElapsed && elapsed >= refreshSec);
            if (chosen == null && needRegular) {
                FrameSelection.WeightedPick pick = FrameSelection.pickWeightedImage(
                        regularCandidates,
                        cycleState,
                        config.selection(),
                        random
                );
                if (pick != null) {
                    chosen = pick.image();
                    selectionPath = pick.reason();
                    reason = force ? "manual" : selectionPath;
                }
            }

            if (chosen == null) {
                long remainingMin = Math.max(1, (refreshSec - elapsed + 59) / 60);
                log.info("Poll OK: {} | Nächster Wechsel in ~{} Min.", summary, remainingMin);
                saveAndPublishState(cycleState, previousFrame);
                return false;
            }

            if (chosen.href().equals(cycleState.getCurrentSourceKey()) && previousFrame != null && !force
                    && !selectionPath.equals("speed_queue") && !speedQueueExpired) {
                log.info("Bild '{}' ist bereits aktiv – überspringe.", chosen.name());
                cycleState.setLastRefreshEpochSec(nowSec);
                saveAndPublishState(cycleState, previousFrame);
                return false;
            }

            long t0 = System.nanoTime();
            byte[] rawBytes = webdav.downloadImage(chosen);
            ProcessedFrame rendered = pipeline.process(rawBytes, config.processing());
            long renderMs = (System.nanoTime() - t0) / 1_000_000;

            String etag = computeEtag(rendered.devicePng());
            long displayedAtSec = Instant.now().getEpochSecond();
            cycleState.setLastRefreshEpochSec(displayedAtSec);
            cycleState.setLastUid(chosen.uid());
            cycleState.setCurrentSourceKey(chosen.href());
            cycleState.setCurrentEtag(etag);
            cycleState.setSelectionPath(selectionPath);
            cycleState.setSpeedQueue(selectionPath.equals("speed_queue"));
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
            if (queueToFinish != null) {
                stateStore.markQueueDone(queueToFinish);
            }
            if (queueToDisplay != null) {
                stateStore.markQueueDisplaying(queueToDisplay.getSourceKey(), Instant.ofEpochSecond(displayedAtSec));
            } else {
                Instant shownAt = Instant.ofEpochSecond(displayedAtSec);
                stateStore.markRegularShown(chosen.href(), shownAt);
            }
            if (queueToDisplay != null && !previousWasSpeedQueue && previousFrame != null
                    && previousSourceKey != null) {
                double threshold = refreshSec * config.speedQueue().victimRefundThresholdRatio();
                if (elapsed < threshold) {
                    stateStore.refundRegularShown(previousSourceKey);
                }
            }
            saveAndPublishState(cycleState, rendered);

            log.info(
                    "Neuer Frame gerendert [{}]: {}/{} in {} ms (Auswahlpfad={}, ETag={}, {} KB)",
                    reason, chosen.folderName(), chosen.name(), renderMs, selectionPath, etag,
                    rendered.devicePng().length / 1024
            );
            return true;
        } finally {
            cycleRunning.set(false);
        }
    }

    public FramePayload getCurrentFrameForClient(String clientIfNoneMatch) {
        FrameStateStore.Snapshot snapshot = stateStore.load();
        stateStore.markClientSeen(clientIfNoneMatch, LocalDateTime.now().format(TS_FORMAT));
        if (snapshot.frame() == null || snapshot.state().getCurrentEtag() == null) {
            return null;
        }
        return new FramePayload(snapshot.frame().devicePng(), snapshot.state().getCurrentEtag());
    }

    public byte[] getPreviewImage(String kind) {
        ProcessedFrame frame = stateStore.load().frame();
        if (frame == null) {
            return null;
        }
        return switch (kind) {
            case "original" -> frame.originalJpg();
            case "simulated" -> frame.simulatedPng();
            case "device" -> frame.devicePng();
            default -> null;
        };
    }

    public StatusSnapshot getStatusSnapshot() {
        FrameStateStore.Snapshot snapshot = stateStore.load();
        FrameState state = snapshot.state();
        String etag = state.getCurrentEtag();
        boolean synced = etag != null && etag.equals(snapshot.clientLastEtag());
        return new StatusSnapshot(
                state.getCurrentMeta(),
                etag != null ? etag : "-",
                snapshot.clientLastSeen() != null ? snapshot.clientLastSeen() : "noch kein Poll",
                synced
        );
    }

    private void saveAndPublishState(FrameState nextState, ProcessedFrame nextFrame) {
        stateStore.save(nextState, nextFrame);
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