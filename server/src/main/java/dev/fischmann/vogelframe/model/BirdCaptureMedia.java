package dev.fischmann.vogelframe.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "bird_capture_media")
public class BirdCaptureMedia {
    @Id
    @Column(name = "capture_id")
    private UUID captureId;
    @Column(name = "raw_image", nullable = false, columnDefinition = "bytea")
    private byte[] rawImage;

    protected BirdCaptureMedia() {
    }

    public BirdCaptureMedia(UUID captureId, byte[] rawImage) {
        this.captureId = captureId;
        this.rawImage = rawImage;
    }

    public UUID getCaptureId() { return captureId; }
    public byte[] getRawImage() { return rawImage; }
}
