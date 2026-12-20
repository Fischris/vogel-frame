package dev.fischmann.vogelframe.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "media_item")
public class MediaItem {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "source_key", nullable = false, unique = true, length = 512)
    private String sourceKey;
    @Column(name = "folder_name", nullable = false, length = 128)
    private String folderName;
    @Column(name = "source_type", nullable = false, length = 32)
    private String sourceType;
    @Column(name = "first_seen_at", nullable = false)
    private Instant firstSeenAt;
    @Column(name = "last_shown_at")
    private Instant lastShownAt;
    @Column(name = "previous_last_shown_at")
    private Instant previousLastShownAt;
    @Column(name = "show_count", nullable = false)
    private int showCount;
    @Column(name = "prio_baseline", nullable = false)
    private boolean prioBaseline;
    @Column(name = "active_in_source", nullable = false)
    private boolean activeInSource = true;

    protected MediaItem() {
    }

    public MediaItem(String sourceKey, String folderName, String sourceType, Instant firstSeenAt) {
        this.sourceKey = sourceKey;
        this.folderName = folderName;
        this.sourceType = sourceType;
        this.firstSeenAt = firstSeenAt;
    }

    public Long getId() { return id; }
    public String getSourceKey() { return sourceKey; }
    public String getFolderName() { return folderName; }
    public String getSourceType() { return sourceType; }
    public Instant getFirstSeenAt() { return firstSeenAt; }
    public Instant getLastShownAt() { return lastShownAt; }
    public Instant getPreviousLastShownAt() { return previousLastShownAt; }
    public int getShowCount() { return showCount; }
    public boolean isPrioBaseline() { return prioBaseline; }
    public boolean isActiveInSource() { return activeInSource; }
    public void setFolderName(String folderName) { this.folderName = folderName; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public void setActiveInSource(boolean activeInSource) { this.activeInSource = activeInSource; }
    public void markShown(Instant now) {
        previousLastShownAt = lastShownAt;
        lastShownAt = now;
        showCount++;
    }
    public void refundShow() {
        showCount = Math.max(0, showCount - 1);
        lastShownAt = previousLastShownAt;
    }
    public void setPrioBaseline(boolean prioBaseline) { this.prioBaseline = prioBaseline; }
}
