package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.service.EffectiveConfigService.ApplyResult;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteConfigFile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RemoteConfigFeedbackTest {

    @Test
    void feedbackContainsLineProblemsAndApplicationFallbackValues() throws Exception {
        String configText = "refresh-interval-minutes = 0\n"
                + "poll-interval-ms = 5000\n"
                + "speed-queue.enabled = vielleicht\n";
        NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenReturn(remoteFile(configText, "config-etag"));
        EffectiveConfigService config = service();
        RemoteConfigSyncService sync = new RemoteConfigSyncService(properties(), webdav, config);

        sync.sync();

        org.mockito.ArgumentCaptor<byte[]> uploaded = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(webdav).writeRemoteConfigFile(eq("_config"), eq("config-fehler.txt"), uploaded.capture());
        String feedback = new String(uploaded.getValue(), StandardCharsets.UTF_8);
        assertTrue(feedback.contains("Letzte Prüfung: "));
        assertTrue(feedback.contains("Zeile 1"));
        assertTrue(feedback.contains("refresh-interval-minutes"));
        assertTrue(feedback.contains("1 bis 1440"));
        assertTrue(feedback.contains("Standardwert: 30"));
        assertTrue(feedback.contains("Zeile 2"));
        assertTrue(feedback.contains("poll-interval-ms"));
        assertTrue(feedback.contains("120000"));
        assertTrue(feedback.contains("Zeile 3"));
        assertTrue(feedback.contains("true oder false"));
        assertTrue(feedback.contains("Standardwert: true"));
        assertTrue(feedback.contains("Alle übrigen gültigen Einstellungen"));
        assertTrue(feedback.contains("automatisch gelöscht"));
        assertFalse(feedback.contains("NumberFormatException"));
        assertFalse(feedback.contains("DateTimeParseException"));
        assertEquals(30, config.current().refreshIntervalMinutes());
    }

    @Test
    void unchangedWarningsDoNotCauseRepeatedUploads() throws Exception {
        String invalid = "refresh-interval-minutes = 0\nspeed-queue.interval-minutes = 5\n";
        String sameWarningButUpdatedValidValue = "refresh-interval-minutes = 0\n"
                + "# Kommentar geändert\n"
                + "speed-queue.interval-minutes = 8\n";
        NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenReturn(remoteFile(invalid, "first-etag"));
        when(webdav.fetchRemoteConfig("_config", "config.txt", "first-etag", null))
                .thenReturn(remoteFile(sameWarningButUpdatedValidValue, "second-etag"));
        RemoteConfigSyncService sync = new RemoteConfigSyncService(properties(), webdav, service());

        sync.sync();
        sync.sync();

        verify(webdav, times(1)).writeRemoteConfigFile(eq("_config"), eq("config-fehler.txt"), any(byte[].class));
    }

    @Test
    void changedMalformedSourceLineUpdatesFeedbackFile() throws Exception {
        NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenReturn(remoteFile("refresh-interval-minutes 60\n", "first-etag"));
        when(webdav.fetchRemoteConfig("_config", "config.txt", "first-etag", null))
                .thenReturn(remoteFile("refresh-interval-minutes 90\n", "second-etag"));
        RemoteConfigSyncService sync = new RemoteConfigSyncService(properties(), webdav, service());

        sync.sync();
        sync.sync();

        org.mockito.ArgumentCaptor<byte[]> uploaded = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(webdav, times(2)).writeRemoteConfigFile(eq("_config"), eq("config-fehler.txt"), uploaded.capture());
        String latestFeedback = new String(uploaded.getValue(), StandardCharsets.UTF_8);
        assertTrue(latestFeedback.contains("Originalzeile: refresh-interval-minutes 90"));
    }

    @Test
    void fixedConfigurationDeletesPreviousFeedbackAndDoesNotDeleteEveryPoll() throws Exception {
        NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenReturn(remoteFile("refresh-interval-minutes = 0\n", "bad-etag"));
        when(webdav.fetchRemoteConfig("_config", "config.txt", "bad-etag", null))
                .thenReturn(remoteFile("refresh-interval-minutes = 60\n", "fixed-etag"));
        when(webdav.fetchRemoteConfig("_config", "config.txt", "fixed-etag", null))
                .thenReturn(new RemoteConfigFile(true, false, "fixed-etag", null, new byte[0]));
        RemoteConfigSyncService sync = new RemoteConfigSyncService(properties(), webdav, service());

        sync.sync();
        sync.sync();
        sync.sync();

        verify(webdav, times(1)).deleteRemoteConfigFile("_config", "config-fehler.txt");
        verify(webdav, times(1)).writeRemoteConfigFile(eq("_config"), eq("config-fehler.txt"), any(byte[].class));
    }

    @Test
    void failedPutIsRetriedOnTheNextPoll() throws Exception {
        NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenReturn(remoteFile("refresh-interval-minutes = 0\n", null),
                        remoteFile("refresh-interval-minutes = 0\n", null));
        doThrow(new IOException("write failed")).doNothing()
                .when(webdav).writeRemoteConfigFile(eq("_config"), eq("config-fehler.txt"), any(byte[].class));
        EffectiveConfigService config = service();
        RemoteConfigSyncService sync = new RemoteConfigSyncService(properties(), webdav, config);

        assertFalse(sync.sync());
        assertFalse(sync.sync());
        assertEquals(30, config.current().refreshIntervalMinutes());
        verify(webdav, times(2)).writeRemoteConfigFile(eq("_config"), eq("config-fehler.txt"), any(byte[].class));
    }

    @Test
    void failedDeleteIsRetriedOnTheNextPoll() throws Exception {
        NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenReturn(remoteFile("refresh-interval-minutes = 0\n", "bad-etag"));
        when(webdav.fetchRemoteConfig("_config", "config.txt", "bad-etag", null))
                .thenReturn(remoteFile("refresh-interval-minutes = 60\n", "fixed-etag"));
        when(webdav.fetchRemoteConfig("_config", "config.txt", "fixed-etag", null))
                .thenReturn(new RemoteConfigFile(true, false, "fixed-etag", null, new byte[0]));
        doThrow(new IOException("delete failed")).doNothing()
                .when(webdav).deleteRemoteConfigFile("_config", "config-fehler.txt");
        EffectiveConfigService config = service();
        RemoteConfigSyncService sync = new RemoteConfigSyncService(properties(), webdav, config);

        assertFalse(sync.sync());
        assertFalse(sync.sync());
        assertFalse(sync.sync());
        assertEquals(60, config.current().refreshIntervalMinutes());
        verify(webdav, times(2)).deleteRemoteConfigFile("_config", "config-fehler.txt");
    }

    private static RemoteConfigFile remoteFile(String content, String etag) {
        return new RemoteConfigFile(true, true, etag, null, content.getBytes(StandardCharsets.UTF_8));
    }

    private static EffectiveConfigService service() {
        return new EffectiveConfigService(properties(), new RemoteConfigParser());
    }

    private static FrameProperties properties() {
        return new FrameProperties(
                null, null, new FrameProperties.Camera(1024), 120_000, 30, 120, 10, null,
                new FrameProperties.Inbox(true, "_Import", "Familie", 10),
                new FrameProperties.Selection(false, new FrameProperties.Recency(true, 30, 50)),
                null,
                new FrameProperties.QuietHours(true, "23:00", "06:00"),
                new FrameProperties.Processing(800, 480, 0.45, 1.35, 1.0, 1.15, 0.92),
                new FrameProperties.SpeedQueue(true, 5, 0.5), null, null
        );
    }
}
