package dev.fischmann.vogelframe.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "speed_queue_entry")
public class SpeedQueueEntry {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "source_key", nullable = false, unique = true, length = 512)
    private String sourceKey;
    @Column(name = "folder_name", nullable = false, length = 128)
    private String folderName;
    @Column(name = "source_type", nullable = false, length = 32)
    private String sourceType;
    @Column(name = "enqueued_at", nullable = false)
    private Instant enqueuedAt;
    @Column(nullable = false, length = 32)
    private String status;
    @Column(name = "displayed_at")
    private Instant displayedAt;

    protected SpeedQueueEntry() {
    }

    public SpeedQueueEntry(String sourceKey, String folderName, String sourceType, Instant enqueuedAt) {
        this.sourceKey = sourceKey;
        this.folderName = folderName;
        this.sourceType = sourceType;
        this.enqueuedAt = enqueuedAt;
        this.status = "PENDING";
    }

    public Long getId() { return id; }
    public String getSourceKey() { return sourceKey; }
    public String getFolderName() { return folderName; }
    public String getSourceType() { return sourceType; }
    public Instant getEnqueuedAt() { return enqueuedAt; }
    public String getStatus() { return status; }
    public Instant getDisplayedAt() { return displayedAt; }
    public void setStatus(String status) { this.status = status; }
    public void setDisplayedAt(Instant displayedAt) { this.displayedAt = displayedAt; }
}
