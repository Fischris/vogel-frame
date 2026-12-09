package dev.fischmann.vogelframe.model;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    private FrameMeta currentMeta;
    private Map<String, List<String>> history = new HashMap<>();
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

    public List<String> getKnownPriorityUids() {
        return knownPriorityUids;
    }

    public void setKnownPriorityUids(List<String> knownPriorityUids) {
        this.knownPriorityUids = knownPriorityUids;
    }
}