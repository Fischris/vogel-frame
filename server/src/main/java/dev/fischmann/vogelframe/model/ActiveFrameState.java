package dev.fischmann.vogelframe.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "active_frame_state")
public class ActiveFrameState {
    @Id
    private Integer id;
    @Column(name = "source_key", length = 512)
    private String sourceKey;
    @Column(name = "folder_name", length = 128)
    private String folderName;
    @Column(length = 128)
    private String etag;
    @Column(name = "selection_path", length = 64)
    private String selectionPath;
    @Column(name = "displayed_at")
    private Instant displayedAt;
    @Column(name = "is_speed_queue", nullable = false)
    private boolean speedQueue;
    @Column(name = "device_png", columnDefinition = "bytea")
    private byte[] devicePng;
    @Column(name = "preview_png", columnDefinition = "bytea")
    private byte[] previewPng;

    protected ActiveFrameState() {
    }

    public ActiveFrameState(Integer id) { this.id = id; }
    public Integer getId() { return id; }
    public String getSourceKey() { return sourceKey; }
    public String getFolderName() { return folderName; }
    public String getEtag() { return etag; }
    public String getSelectionPath() { return selectionPath; }
    public Instant getDisplayedAt() { return displayedAt; }
    public boolean isSpeedQueue() { return speedQueue; }
    public byte[] getDevicePng() { return devicePng; }
    public byte[] getPreviewPng() { return previewPng; }
    public void setSourceKey(String value) { sourceKey = value; }
    public void setFolderName(String value) { folderName = value; }
    public void setEtag(String value) { etag = value; }
    public void setSelectionPath(String value) { selectionPath = value; }
    public void setDisplayedAt(Instant value) { displayedAt = value; }
    public void setSpeedQueue(boolean value) { speedQueue = value; }
    public void setDevicePng(byte[] value) { devicePng = value; }
    public void setPreviewPng(byte[] value) { previewPng = value; }
}
