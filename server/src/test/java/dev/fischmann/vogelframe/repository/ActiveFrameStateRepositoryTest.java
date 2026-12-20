package dev.fischmann.vogelframe.repository;

import dev.fischmann.vogelframe.image.Spectra6ImagePipeline.ProcessedFrame;
import dev.fischmann.vogelframe.model.BirdCapture;
import dev.fischmann.vogelframe.model.FrameState;
import dev.fischmann.vogelframe.model.MediaItem;
import dev.fischmann.vogelframe.service.BirdCaptureService;
import dev.fischmann.vogelframe.service.FrameStateStore;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteFolder;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActiveFrameStateRepositoryTest {
    @Autowired
    private FrameStateStore stateStore;
    @Autowired
    private BirdCaptureService captureService;
    @Autowired
    private BirdCaptureRepository captures;
    @Autowired
    private BirdCaptureMediaRepository captureMedia;
    @Autowired
    private SpeedQueueEntryRepository speedQueue;
    @Autowired
    private MediaItemRepository mediaItems;
    @Autowired
    private MockMvc mockMvc;

    @Test
    void liquibaseSchemaPersistsFrameQueueAndCaptureBlob() {
        FrameState state = new FrameState();
        state.setLastRefreshEpochSec(12);
        state.setCurrentSourceKey("/bilderrahmen/30_Familie/frame.jpg");
        state.setCurrentEtag("\"frame-etag\"");
        state.setCurrentMeta(new FrameState.FrameMeta("30_Familie", "frame.jpg", "rotation:new", "now", 1));
        ProcessedFrame frame = new ProcessedFrame(new byte[]{1, 2, 3}, new byte[]{4, 5}, null);

        stateStore.save(state, frame);
        String firstImport = "/bilderrahmen/30_Familie/import.jpg";
        String secondImport = "/bilderrahmen/30_Familie/import-2.jpg";
        stateStore.enqueueImportedImages(List.of(firstImport, secondImport, firstImport));

        var loaded = stateStore.load();
        assertEquals(12, loaded.state().getLastRefreshEpochSec());
        assertEquals(state.getCurrentSourceKey(), loaded.state().getCurrentSourceKey());
        assertArrayEquals(frame.devicePng(), loaded.frame().devicePng());
        assertEquals(2, speedQueue.countByStatus("PENDING"));
        assertEquals(firstImport, stateStore.nextPendingQueueEntry().getSourceKey());
        stateStore.markQueueDisplaying(firstImport, Instant.now());
        stateStore.markQueueDone(firstImport);
        assertEquals(secondImport, stateStore.nextPendingQueueEntry().getSourceKey());

        RemoteFolder folder = new RemoteFolder("30_Familie", "/bilderrahmen/30_Familie", 10);
        RemoteImage manuallyAdded = new RemoteImage("manual.jpg", "/bilderrahmen/30_Familie/manual.jpg",
                "etag", Instant.now(), "30_Familie");
        stateStore.syncMediaCatalog(List.of(folder), Map.of(folder.name(), List.of(manuallyAdded)));
        assertEquals(2, speedQueue.count());

        Instant firstShown = Instant.parse("2026-01-01T00:00:00Z");
        Instant secondShown = firstShown.plusSeconds(60);
        stateStore.markRegularShown(manuallyAdded.href(), firstShown);
        stateStore.markRegularShown(manuallyAdded.href(), secondShown);
        MediaItem manuallyAddedItem = mediaItems.findBySourceKey(manuallyAdded.href()).orElseThrow();
        assertEquals(2, manuallyAddedItem.getShowCount());
        stateStore.refundRegularShown(manuallyAdded.href());
        manuallyAddedItem = mediaItems.findBySourceKey(manuallyAdded.href()).orElseThrow();
        assertEquals(1, manuallyAddedItem.getShowCount());
        assertEquals(firstShown, manuallyAddedItem.getLastShownAt());

        UUID id = UUID.randomUUID();
        byte[] raw = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};
        BirdCapture capture = new BirdCapture(id, "esp32", Instant.now(), "image/jpeg",
                raw.length, "0123456789abcdef", "PIR", -61, 3900);
        captureService.save(capture, raw);
        assertEquals("PENDING", captures.findById(id).orElseThrow().getAnalysisStatus());
        assertArrayEquals(raw, captureMedia.findById(id).orElseThrow().getRawImage());
    }

    @Test
    void cameraRawAndMultipartEndpointsPersistAndReturnStoredJpegs() throws Exception {
        byte[] raw = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x11};
        String uploadResponse = mockMvc.perform(post("/api/v1/camera/captures")
                        .header("Authorization", "Bearer test-camera-token")
                        .header("X-Device-Id", "desk-esp32")
                        .contentType("image/jpeg")
                        .content(raw))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.deviceId").value("desk-esp32"))
                .andExpect(jsonPath("$.analysisStatus").value("PENDING"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(uploadResponse);
        if (!matcher.find()) {
            throw new AssertionError("Upload response omitted capture id.");
        }
        String id = matcher.group(1);

        mockMvc.perform(get("/api/v1/camera/captures/{id}/image", id)
                        .header("Authorization", "Bearer test-api-token"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("image/jpeg"))
                .andExpect(content().bytes(raw));
        mockMvc.perform(get("/api/v1/camera/captures")
                        .header("Authorization", "Bearer test-api-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id));

        MockMultipartFile multipartImage = new MockMultipartFile("image", "capture.jpg", "image/jpeg", raw);
        mockMvc.perform(multipart("/api/v1/camera/captures")
                        .file(multipartImage)
                        .header("Authorization", "Bearer test-camera-token"))
                .andExpect(status().isCreated());
    }
}
