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
    private String currentSourceKey;
    private String currentEtag;
    private FrameMeta currentMeta;
    private String selectionPath;
    private boolean speedQueue;
    private Map<String, List<String>> history = new HashMap<>();
    private Map<String, Set<String>> knownImages = new HashMap<>();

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

    public String getCurrentSourceKey() {
        return currentSourceKey;
    }

    public void setCurrentSourceKey(String currentSourceKey) {
        this.currentSourceKey = currentSourceKey;
    }

    public String getSelectionPath() {
        return selectionPath;
    }

    public void setSelectionPath(String selectionPath) {
        this.selectionPath = selectionPath;
    }

    public boolean isSpeedQueue() {
        return speedQueue;
    }

    public void setSpeedQueue(boolean speedQueue) {
        this.speedQueue = speedQueue;
    }

    public void setCurrentEtag(String currentEtag) {
        this.currentEtag = currentEtag;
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

    public FrameState copy() {
        FrameState copy = new FrameState();
        copy.lastRefreshEpochSec = lastRefreshEpochSec;
        copy.lastUid = lastUid;
        copy.currentSourceKey = currentSourceKey;
        copy.currentEtag = currentEtag;
        copy.currentMeta = currentMeta;
        copy.selectionPath = selectionPath;
        copy.speedQueue = speedQueue;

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
        return copy;
    }
}