package dev.fischmann.vogelframe.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class FrameState {

    public record FrameMeta(
            String folder,
            String filename,
            String reason,
            String renderedAt,
            long renderMs
    ) {
    }

    private long lastRefreshEpochSec = 0L;
    private String lastUid;
    private String currentEtag;
    private String currentFrameVersion;
    private FrameMeta currentMeta;
    private Map<String, List<String>> history = new HashMap<>();
    private Map<String, Set<String>> knownImages = new HashMap<>();
    private Map<String, List<String>> newImagesQueue = new HashMap<>();
    private List<String> knownPriorityUids;

    public long getLastRefreshEpochSec() {
        return lastRefreshEpochSec;
    }

    public void setLastRefreshEpochSec(long lastRefreshEpochSec) {
        this.lastRefreshEpochSec = lastRefreshEpochSec;
    }

    public String getLastUid() {
        return lastUid;
    }

    public void setLastUid(String lastUid) {
        this.lastUid = lastUid;
    }

    public String getCurrentEtag() {
        return currentEtag;
    }

    public void setCurrentEtag(String currentEtag) {
        this.currentEtag = currentEtag;
    }

    public String getCurrentFrameVersion() {
        return currentFrameVersion;
    }

    public void setCurrentFrameVersion(String currentFrameVersion) {
        this.currentFrameVersion = currentFrameVersion;
    }

    public FrameMeta getCurrentMeta() {
        return currentMeta;
    }

    public void setCurrentMeta(FrameMeta currentMeta) {
        this.currentMeta = currentMeta;
    }

    public Map<String, List<String>> getHistory() {
        return history;
    }

    public void setHistory(Map<String, List<String>> history) {
        this.history = history != null ? history : new HashMap<>();
    }

    public Map<String, Set<String>> getKnownImages() {
        return knownImages;
    }

    public void setKnownImages(Map<String, Set<String>> knownImages) {
        this.knownImages = knownImages != null ? knownImages : new HashMap<>();
    }

    public Map<String, List<String>> getNewImagesQueue() {
        return newImagesQueue;
    }

    public void setNewImagesQueue(Map<String, List<String>> newImagesQueue) {
        this.newImagesQueue = newImagesQueue != null ? newImagesQueue : new HashMap<>();
    }

    public List<String> getKnownPriorityUids() {
        return knownPriorityUids;
    }

    public void setKnownPriorityUids(List<String> knownPriorityUids) {
        this.knownPriorityUids = knownPriorityUids;
    }

    public FrameState copy() {
        FrameState copy = new FrameState();
        copy.lastRefreshEpochSec = lastRefreshEpochSec;
        copy.lastUid = lastUid;
        copy.currentEtag = currentEtag;
        copy.currentFrameVersion = currentFrameVersion;
        copy.currentMeta = currentMeta;

        Map<String, List<String>> copiedHistory = new HashMap<>();
        if (history != null) {
            history.forEach((folder, uids) -> {
                if (folder != null) {
                    copiedHistory.put(
                            folder,
                            uids == null ? new ArrayList<>() : new ArrayList<>(uids)
                    );
                }
            });
        }
        copy.history = copiedHistory;
        Map<String, Set<String>> copiedKnownImages = new HashMap<>();
        if (knownImages != null) {
            knownImages.forEach((folder, paths) -> {
                if (folder != null) {
                    copiedKnownImages.put(folder, paths == null ? new java.util.HashSet<>() : new java.util.HashSet<>(paths));
                }
            });
        }
        copy.knownImages = copiedKnownImages;
        Map<String, List<String>> copiedNewImagesQueue = new HashMap<>();
        if (newImagesQueue != null) {
            newImagesQueue.forEach((folder, paths) -> {
                if (folder != null) {
                    copiedNewImagesQueue.put(folder, paths == null ? new ArrayList<>() : new ArrayList<>(paths));
                }
            });
        }
        copy.newImagesQueue = copiedNewImagesQueue;
        copy.knownPriorityUids = knownPriorityUids == null ? null : new ArrayList<>(knownPriorityUids);
        return copy;
    }
}