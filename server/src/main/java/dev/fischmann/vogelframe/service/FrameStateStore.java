package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.image.Spectra6ImagePipeline.ProcessedFrame;
import dev.fischmann.vogelframe.model.ActiveFrameState;
import dev.fischmann.vogelframe.model.FrameState;
import dev.fischmann.vogelframe.model.MediaItem;
import dev.fischmann.vogelframe.model.SpeedQueueEntry;
import dev.fischmann.vogelframe.repository.ActiveFrameStateRepository;
import dev.fischmann.vogelframe.repository.MediaItemRepository;
import dev.fischmann.vogelframe.repository.SpeedQueueEntryRepository;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteFolder;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class FrameStateStore {
    private static final int SINGLETON_ID = 1;

    public record Snapshot(FrameState state, ProcessedFrame frame, String clientLastSeen, String clientLastEtag) {
    }

    private final ActiveFrameStateRepository activeFrames;
    private final MediaItemRepository mediaItems;
    private final SpeedQueueEntryRepository speedQueue;
    private volatile String clientLastSeen;
    private volatile String clientLastEtag;

    public FrameStateStore(
            ActiveFrameStateRepository activeFrames,
            MediaItemRepository mediaItems,
            SpeedQueueEntryRepository speedQueue
    ) {
        this.activeFrames = activeFrames;
        this.mediaItems = mediaItems;
        this.speedQueue = speedQueue;
    }

    @Transactional
    public Snapshot load() {
        ActiveFrameState row = activeFrames.findById(SINGLETON_ID)
                .orElseGet(() -> activeFrames.save(new ActiveFrameState(SINGLETON_ID)));
        FrameState state = new FrameState();
        state.setCurrentSourceKey(row.getSourceKey());
        state.setLastUid(row.getSourceKey());
        state.setCurrentEtag(row.getEtag());
        state.setSelectionPath(row.getSelectionPath());
        state.setSpeedQueue(row.isSpeedQueue());
        if (row.getDisplayedAt() != null) {
            state.setLastRefreshEpochSec(row.getDisplayedAt().getEpochSecond());
            String filename = row.getSourceKey() == null ? "" : row.getSourceKey()
                    .substring(row.getSourceKey().lastIndexOf('/') + 1);
            state.setCurrentMeta(new FrameState.FrameMeta(
                    row.getFolderName(), filename, row.getSelectionPath(),
                    row.getDisplayedAt().toString(), 0
            ));
        }
        ProcessedFrame frame = row.getDevicePng() == null ? null
                : new ProcessedFrame(row.getDevicePng(), row.getPreviewPng(), null);
        return new Snapshot(state, frame, clientLastSeen, clientLastEtag);
    }

    @Transactional
    public void save(FrameState state, ProcessedFrame frame) {
        ActiveFrameState row = activeFrames.findById(SINGLETON_ID)
                .orElseGet(() -> new ActiveFrameState(SINGLETON_ID));
        row.setSourceKey(state.getCurrentSourceKey());
        row.setFolderName(state.getCurrentMeta() == null ? null : state.getCurrentMeta().folder());
        row.setEtag(state.getCurrentEtag());
        row.setSelectionPath(state.getSelectionPath());
        row.setSpeedQueue(state.isSpeedQueue());
        row.setDisplayedAt(state.getLastRefreshEpochSec() == 0 ? null
                : Instant.ofEpochSecond(state.getLastRefreshEpochSec()));
        if (frame != null) {
            row.setDevicePng(frame.devicePng());
            row.setPreviewPng(frame.simulatedPng());
        }
        activeFrames.save(row);
    }

    public void markClientSeen(String etag, String timestamp) {
        clientLastEtag = etag;
        clientLastSeen = timestamp;
    }

    @Transactional
    public void enqueueImportedImages(List<String> paths) {
        Instant now = Instant.now();
        for (String path : paths) {
            if (speedQueue.existsBySourceKey(path)) {
                continue;
            }
            String folder = folderFromKey(path);
            mediaItems.findBySourceKey(path).orElseGet(() ->
                    mediaItems.save(new MediaItem(path, folder, "NEXTCLOUD", now)));
            speedQueue.save(new SpeedQueueEntry(path, folder, "NEXTCLOUD", now));
        }
    }

    @Transactional
    public void syncMediaCatalog(List<RemoteFolder> folders, Map<String, List<RemoteImage>> imagesByFolder) {
        mediaItems.findAll().stream()
                .filter(item -> "NEXTCLOUD".equals(item.getSourceType()))
                .forEach(item -> item.setActiveInSource(false));
        for (RemoteFolder folder : folders) {
            for (RemoteImage image : imagesByFolder.getOrDefault(folder.name(), List.of())) {
                MediaItem item = mediaItems.findBySourceKey(image.href())
                        .orElseGet(() -> new MediaItem(image.href(), folder.name(), "NEXTCLOUD", Instant.now()));
                item.setFolderName(folder.name());
                item.setSourceType("NEXTCLOUD");
                item.setActiveInSource(true);
                mediaItems.save(item);
            }
        }
    }

    @Transactional
    public void hydrateRotationHistory(FrameState state, Map<String, List<RemoteImage>> imagesByFolder) {
        for (Map.Entry<String, List<RemoteImage>> folder : imagesByFolder.entrySet()) {
            List<String> shown = state.getHistory().computeIfAbsent(folder.getKey(), ignored -> new ArrayList<>());
            for (RemoteImage image : folder.getValue()) {
                MediaItem item = mediaItems.findBySourceKey(image.href()).orElse(null);
                if (item != null && item.getShowCount() > 0 && !shown.contains(image.uid())) {
                    shown.add(image.uid());
                }
            }
        }
    }

    @Transactional
    public Set<String> findNewPrioritySources(List<String> sourceKeys) {
        List<MediaItem> items = mediaItems.findBySourceKeyIn(sourceKeys);
        boolean baselineExists = items.stream().anyMatch(MediaItem::isPrioBaseline);
        if (!baselineExists) {
            items.forEach(item -> item.setPrioBaseline(true));
            return Set.of();
        }
        Set<String> newSources = new HashSet<>();
        for (MediaItem item : items) {
            if (!item.isPrioBaseline()) {
                newSources.add(item.getSourceKey());
                item.setPrioBaseline(true);
            }
        }
        return newSources;
    }

    @Transactional
    public List<SpeedQueueEntry> pendingQueue() {
        return speedQueue.findByStatusOrderByEnqueuedAtAscIdAsc("PENDING");
    }

    @Transactional
    public void cancelMissingQueueEntries(Set<String> currentKeys) {
        for (SpeedQueueEntry entry : pendingQueue()) {
            if (!currentKeys.contains(entry.getSourceKey())) {
                entry.setStatus("CANCELLED");
            }
        }
    }

    @Transactional
    public SpeedQueueEntry nextPendingQueueEntry() {
        return speedQueue.findFirstByStatusOrderByEnqueuedAtAscIdAsc("PENDING").orElse(null);
    }

    @Transactional
    public void markQueueDisplaying(String sourceKey, Instant displayedAt) {
        speedQueue.findBySourceKeyAndStatus(sourceKey, "PENDING").ifPresent(entry -> {
            entry.setStatus("DISPLAYING");
            entry.setDisplayedAt(displayedAt);
        });
    }

    @Transactional
    public void markQueueDone(String sourceKey) {
        speedQueue.findBySourceKeyAndStatus(sourceKey, "DISPLAYING")
                .ifPresent(entry -> entry.setStatus("DONE"));
    }

    @Transactional
    public void markRegularShown(String sourceKey, Instant shownAt) {
        mediaItems.findBySourceKey(sourceKey).ifPresent(item -> item.markShown(shownAt));
    }

    @Transactional
    public void refundRegularShown(String sourceKey) {
        mediaItems.findBySourceKey(sourceKey).ifPresent(MediaItem::refundShow);
    }

    @Transactional(readOnly = true)
    public List<MediaItem> mediaItemsByKeys(Iterable<String> keys) {
        return mediaItems.findBySourceKeyIn(keys);
    }

    private static String folderFromKey(String key) {
        String path = key.endsWith("/") ? key.substring(0, key.length() - 1) : key;
        int lastSlash = path.lastIndexOf('/');
        if (lastSlash <= 0) {
            return "Imported";
        }
        int previousSlash = path.lastIndexOf('/', lastSlash - 1);
        return path.substring(previousSlash + 1, lastSlash);
    }
}
