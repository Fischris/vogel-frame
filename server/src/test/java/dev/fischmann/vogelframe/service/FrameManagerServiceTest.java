package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline.ProcessedFrame;
import dev.fischmann.vogelframe.model.FrameState;
import dev.fischmann.vogelframe.model.SpeedQueueEntry;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteConfigFile;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteFolder;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FrameManagerServiceTest {
    private static final String OLD_KEY = "/25_Familie/old.jpg";
    private static final String NEW_KEY = "/25_Familie/new.jpg";

    @Test
    void importedItemInterruptsAfterCooldownAndDoesNotConsumeRegularRotationCredit() throws Exception {
        Fixture fixture = new Fixture(120, false);

        assertTrue(fixture.service.runCycle(false));

        verify(fixture.store).enqueueImportedImages(List.of(NEW_KEY));
        verify(fixture.store).markQueueDisplaying(eq(NEW_KEY), any(Instant.class));
        verify(fixture.store).refundRegularShown(OLD_KEY);
        verify(fixture.store, never()).markRegularShown(eq(NEW_KEY), any(Instant.class));
    }

    @Test
    void victimIsNotRefundedAfterHalfTheRegularInterval() throws Exception {
        Fixture fixture = new Fixture(16 * 60, false);

        assertTrue(fixture.service.runCycle(false));

        verify(fixture.store, never()).refundRegularShown(OLD_KEY);
        verify(fixture.store).markQueueDisplaying(eq(NEW_KEY), any(Instant.class));
    }

    @Test
    void activeSpeedQueueImageIsHeldForFiveMinutes() throws Exception {
        Fixture fixture = new Fixture(4 * 60, true);

        org.junit.jupiter.api.Assertions.assertFalse(fixture.service.runCycle(false));

        verify(fixture.webdav, never()).downloadImage(any(RemoteImage.class));
        verify(fixture.store, never()).markQueueDone(any(String.class));
    }

    @Test
    void expiredSpeedQueueAdvancesFifoThenReturnsToRegularRotation() throws Exception {
        Fixture nextItem = new Fixture(6 * 60, true,
                new SpeedQueueEntry(NEW_KEY, "25_Familie", "NEXTCLOUD", Instant.now()));
        assertTrue(nextItem.service.runCycle(false));
        verify(nextItem.store).markQueueDone(OLD_KEY);
        verify(nextItem.store).markQueueDisplaying(eq(NEW_KEY), any(Instant.class));

        Fixture queueDrained = new Fixture(6 * 60, true, null);
        assertTrue(queueDrained.service.runCycle(false));
        verify(queueDrained.store).markQueueDone(OLD_KEY);
        verify(queueDrained.store).markRegularShown(eq(NEW_KEY), any(Instant.class));
    }

    @Test
    void processingRerenderRemainsPendingUntilItSucceedsAndPersists() throws Exception {
        Fixture fixture = new Fixture(120, false);
        byte[] remoteConfig = "processing.color-boost = 1.8\n".getBytes(StandardCharsets.UTF_8);
        when(fixture.webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenReturn(
                        new RemoteConfigFile(true, true, null, null, remoteConfig),
                        new RemoteConfigFile(true, true, null, null, remoteConfig));
        when(fixture.webdav.downloadImage(fixture.oldImage))
                .thenThrow(new IOException("temporary download failure"))
                .thenReturn(new byte[]{7, 8, 9});
        FrameProperties.Processing updatedProcessing = new FrameProperties.Processing(
                800, 480, 0.45, 1.8, 1.0, 1.15, 0.92);
        ProcessedFrame updatedFrame = new ProcessedFrame(new byte[]{9}, new byte[]{8}, new byte[]{7});
        when(fixture.pipeline.process(any(byte[].class), eq(updatedProcessing))).thenReturn(updatedFrame);

        assertThrows(IOException.class, () -> fixture.service.runCycle(false));
        verify(fixture.store, never()).save(any(FrameState.class), eq(updatedFrame));

        assertTrue(fixture.service.runCycle(false));

        verify(fixture.webdav, times(2)).downloadImage(fixture.oldImage);
        verify(fixture.store, times(2)).save(any(FrameState.class), eq(updatedFrame));
    }

    private static final class Fixture {
        private final NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        private final Spectra6ImagePipeline pipeline = mock(Spectra6ImagePipeline.class);
        private final InboxFileImporter importer = mock(InboxFileImporter.class);
        private final FrameStateStore store = mock(FrameStateStore.class);
        private final FrameManagerService service;
        private final RemoteImage oldImage;

        private Fixture(long activeSeconds, boolean activeIsSpeedQueue) throws Exception {
            this(activeSeconds, activeIsSpeedQueue,
                    activeIsSpeedQueue ? null
                            : new SpeedQueueEntry(NEW_KEY, "25_Familie", "NEXTCLOUD", Instant.now()));
        }

        private Fixture(long activeSeconds, boolean activeIsSpeedQueue, SpeedQueueEntry pending) throws Exception {
            FrameProperties properties = new FrameProperties(
                    "api", "camera", new FrameProperties.Camera(5 * 1024 * 1024),
                    60_000, 30, 60, 10, null,
                    new FrameProperties.Inbox(true, "_Import", "Familie", 10),
                    new FrameProperties.Selection(
                            new FrameProperties.Recency(false, 30, 50)),
                    null, new FrameProperties.QuietHours(false, "23:00", "06:00"),
                    new FrameProperties.Processing(800, 480, 0.45, 1.35, 1.0, 1.15, 0.92),
                    new FrameProperties.SpeedQueue(true, 5, 0.5), null, null
            );
            EffectiveConfigService effectiveConfig = new EffectiveConfigService(properties, new RemoteConfigParser());
            RemoteConfigSyncService remoteConfigSync = new RemoteConfigSyncService(properties, webdav, effectiveConfig);
            service = new FrameManagerService(
                    properties, webdav, pipeline, importer, store, effectiveConfig, remoteConfigSync);
            when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                    .thenReturn(new RemoteConfigFile(true, false, null, null, new byte[0]));
            FrameState state = new FrameState();
            state.setLastRefreshEpochSec(Instant.now().getEpochSecond() - activeSeconds);
            state.setCurrentSourceKey(OLD_KEY);
            state.setCurrentEtag("\"old-etag\"");
            state.setLastUid(OLD_KEY + "::old-etag");
            state.setCurrentMeta(new FrameState.FrameMeta("25_Familie", "old.jpg",
                    activeIsSpeedQueue ? "speed_queue" : "rotation:new", "then", 1));
            state.setSpeedQueue(activeIsSpeedQueue);
            ProcessedFrame previous = new ProcessedFrame(new byte[]{1}, new byte[]{2}, new byte[]{3});
            when(store.load()).thenReturn(new FrameStateStore.Snapshot(state, previous, null, null));
            when(importer.importAvailableFiles()).thenReturn(activeIsSpeedQueue ? List.of() : List.of(NEW_KEY));
            RemoteFolder folder = new RemoteFolder("25_Familie", "/25_Familie", 10);
            oldImage = new RemoteImage("old.jpg", OLD_KEY, "old-etag", Instant.EPOCH, "25_Familie");
            RemoteImage newImage = new RemoteImage("new.jpg", NEW_KEY, "new-etag", Instant.EPOCH, "25_Familie");
            when(webdav.listFolders(10)).thenReturn(List.of(folder));
            when(webdav.listImages(folder, 10_000)).thenReturn(List.of(oldImage, newImage));
            when(store.nextPendingQueueEntry()).thenReturn(pending);
            when(webdav.downloadImage(newImage)).thenReturn(new byte[]{1, 2, 3});
            when(pipeline.process(any(byte[].class), eq(properties.processing())))
                    .thenReturn(new ProcessedFrame(new byte[]{4}, new byte[]{5}, new byte[]{6}));
        }
    }
}
