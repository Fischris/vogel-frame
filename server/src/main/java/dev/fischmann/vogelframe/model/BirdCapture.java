package dev.fischmann.vogelframe.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "bird_capture")
public class BirdCapture {
    @Id
    private UUID id;
    @Column(name = "device_id", nullable = false, length = 128)
    private String deviceId;
    @Column(name = "captured_at", nullable = false)
    private Instant capturedAt;
    @Column(name = "content_type", nullable = false, length = 64)
    private String contentType;
    @Column(name = "file_size_bytes", nullable = false)
    private long fileSizeBytes;
    @Column(nullable = false, length = 64)
    private String sha256;
    @Column(name = "trigger_reason", length = 32)
    private String triggerReason;
    @Column(name = "wifi_rssi")
    private Integer wifiRssi;
    @Column(name = "battery_mv")
    private Integer batteryMv;
    @Column(name = "analysis_status", nullable = false, length = 32)
    private String analysisStatus = "PENDING";
    @Column(length = 128)
    private String species;
    private Double confidence;
    @Column(name = "promoted_to_frame", nullable = false)
    private boolean promotedToFrame;

    protected BirdCapture() {
    }

    public BirdCapture(UUID id, String deviceId, Instant capturedAt, String contentType, long fileSizeBytes,
                       String sha256, String triggerReason, Integer wifiRssi, Integer batteryMv) {
        this.id = id;
        this.deviceId = deviceId;
        this.capturedAt = capturedAt;
        this.contentType = contentType;
        this.fileSizeBytes = fileSizeBytes;
        this.sha256 = sha256;
        this.triggerReason = triggerReason;
        this.wifiRssi = wifiRssi;
        this.batteryMv = batteryMv;
    }

    public UUID getId() { return id; }
    public String getDeviceId() { return deviceId; }
    public Instant getCapturedAt() { return capturedAt; }
    public String getContentType() { return contentType; }
    public long getFileSizeBytes() { return fileSizeBytes; }
    public String getSha256() { return sha256; }
    public String getAnalysisStatus() { return analysisStatus; }
}
