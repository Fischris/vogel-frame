package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteConfigFile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EffectiveConfigServiceTest {

    @Test
    void parsesCommentsBomCrLfAndQuotedTimes() {
        RemoteConfigParser parser = new RemoteConfigParser();

        var parsed = parser.parse("\uFEFF# comment\r\n refresh-interval-minutes = 45 # inline\r\n"
                + "quiet-hours.start = \"23:59\"\r\nquiet-hours.end = '06:00'\r\n");

        assertEquals(3, parsed.entries().size());
        assertEquals("23:59", parsed.entries().get(1).value());
        assertEquals("06:00", parsed.entries().get(2).value());
    }

    @Test
    void ignoresMalformedAndUnsupportedKeys() {
        RemoteConfigParser parser = new RemoteConfigParser();

        var parsed = parser.parse("not a setting\npoll-interval-ms = 10\nrefresh-interval-minutes = 45\n");

        assertEquals(1, parsed.entries().size());
        assertEquals("refresh-interval-minutes", parsed.entries().getFirst().key());
        assertEquals(2, parsed.warnings().size());
    }

    @Test
    void acceptsValidOverridesAndGermanDecimalComma() {
        EffectiveConfigService service = service();

        service.applyRemoteConfig("""
                refresh-interval-minutes = 90
                speed-queue.enabled = false
                speed-queue.interval-minutes = 12
                quiet-hours.enabled = false
                quiet-hours.start = '22:15'
                quiet-hours.end = "07:30"
                selection.new-images-first = true
                selection.recency.enabled = false
                selection.recency.recent-pool-size = 80
                selection.recency.recent-weight-percent = 65
                processing.s-curve-strength = 0,65
                processing.color-boost = 1.8
                processing.autocontrast-cutoff = 2.5
                processing.sharpness = 2
                processing.dither-strength = 0.1
                """);

        EffectiveConfigService.Snapshot config = service.current();
        assertEquals(90, config.refreshIntervalMinutes());
        assertFalse(config.speedQueue().enabled());
        assertEquals(12, config.speedQueue().intervalMinutes());
        assertFalse(config.quietHours().enabled());
        assertEquals("22:15", config.quietHours().start());
        assertTrue(config.selection().newImagesFirst());
        assertFalse(config.selection().recency().enabled());
        assertEquals(80, config.selection().recency().recentPoolSize());
        assertEquals(65, config.selection().recency().recentWeightPercent());
        assertEquals(0.65, config.processing().sCurveStrength(), 0.000001);
        assertEquals(1.8, config.processing().colorBoost(), 0.000001);
        assertEquals(2.5, config.processing().autocontrastCutoff(), 0.000001);
        assertEquals(2.0, config.processing().sharpness(), 0.000001);
        assertEquals(0.1, config.processing().ditherStrength(), 0.000001);
    }

    @Test
    void missingKeysUseApplicationDefaults() {
        EffectiveConfigService service = service();

        service.applyRemoteConfig("refresh-interval-minutes = 60\n");

        assertEquals(60, service.current().refreshIntervalMinutes());
        assertEquals(5, service.current().speedQueue().intervalMinutes());
        assertEquals("23:00", service.current().quietHours().start());
        assertFalse(service.current().selection().newImagesFirst());
        assertEquals(30, service.current().selection().recency().recentPoolSize());
        assertEquals(0.45, service.current().processing().sCurveStrength(), 0.000001);
    }

    @Test
    void invalidAndOutOfRangeValuesFallBackIndividually() {
        EffectiveConfigService service = service();

        service.applyRemoteConfig("""
                refresh-interval-minutes = 0
                speed-queue.enabled = yes
                quiet-hours.start = 25:61
                selection.recency.recent-pool-size = 1001
                selection.recency.recent-weight-percent = nope
                processing.s-curve-strength = 1.1
                processing.color-boost = 0.1
                processing.autocontrast-cutoff = 21
                processing.sharpness = 3.1
                processing.dither-strength = NaN
                speed-queue.interval-minutes = 20
                """);

        EffectiveConfigService.Snapshot config = service.current();
        assertEquals(30, config.refreshIntervalMinutes());
        assertTrue(config.speedQueue().enabled());
        assertEquals(20, config.speedQueue().intervalMinutes());
        assertEquals("23:00", config.quietHours().start());
        assertEquals(30, config.selection().recency().recentPoolSize());
        assertEquals(50, config.selection().recency().recentWeightPercent());
        assertEquals(0.45, config.processing().sCurveStrength(), 0.000001);
        assertEquals(1.35, config.processing().colorBoost(), 0.000001);
        assertEquals(1.0, config.processing().autocontrastCutoff(), 0.000001);
        assertEquals(1.15, config.processing().sharpness(), 0.000001);
        assertEquals(0.92, config.processing().ditherStrength(), 0.000001);
    }

    @Test
    void duplicateKeysAreReportedAndFallBackToApplicationDefaults() {
        EffectiveConfigService config = service();
        EffectiveConfigService.ApplyResult result = config.applyRemoteConfig(
                "refresh-interval-minutes = 60\nrefresh-interval-minutes = 90\nspeed-queue.interval-minutes = 8\n");

        assertEquals(1, result.warnings().size());
        assertEquals(2, result.warnings().getFirst().lineNumber());
        assertTrue(result.warnings().getFirst().reason().contains("mehrfach"));
        assertEquals("30", result.warnings().getFirst().fallbackValue());
        assertEquals(30, config.current().refreshIntervalMinutes());
    }

    @Test
    void identicalQuietHourTimesAreReportedAndBothRevertToDefaults() {
        EffectiveConfigService config = service();
        EffectiveConfigService.ApplyResult result = config.applyRemoteConfig("""
                quiet-hours.enabled = true
                quiet-hours.start = "21:30"
                quiet-hours.end = "21:30"
                refresh-interval-minutes = 45
                """);

        assertEquals(1, result.warnings().size());
        assertEquals(3, result.warnings().getFirst().lineNumber());
        assertTrue(result.warnings().getFirst().reason().contains("dürfen nicht identisch sein"));
        assertEquals("23:00 bis 06:00", result.warnings().getFirst().fallbackValue());
        assertEquals("23:00", config.current().quietHours().start());
        assertEquals("06:00", config.current().quietHours().end());
        assertEquals(45, config.current().refreshIntervalMinutes());
    }

    @Test
    void templateIsGermanAndContainsYamlDefaults() {
        EffectiveConfigService service = service();

        String template = service.defaultTemplate();

        assertTrue(template.contains("Nachtruhe"));
        assertTrue(template.contains("refresh-interval-minutes = 30"));
        assertTrue(template.contains("quiet-hours.start = \"23:00\""));
        assertTrue(template.contains("processing.s-curve-strength = 0.45"));
    }

    @Test
    void defaultTemplateParsesWithoutWarningsInUsAndGermanLocales() {
        Locale previousLocale = Locale.getDefault();
        try {
            for (Locale locale : List.of(Locale.US, Locale.GERMANY)) {
                Locale.setDefault(locale);
                EffectiveConfigService config = service();
                EffectiveConfigService.ApplyResult result = config.applyRemoteConfig(config.defaultTemplate());
                assertEquals(0, result.warnings().size(), "locale " + locale);
            }
        } finally {
            Locale.setDefault(previousLocale);
        }
    }

    @Test
    void createsDefaultTemplateOnlyAfterRemoteFileIsMissing() throws Exception {
        FrameProperties properties = properties();
        NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenReturn(new RemoteConfigFile(false, true, null, null, new byte[0]));
        when(webdav.createRemoteConfigIfMissing(eq("_config"), eq("config.txt"), any(byte[].class)))
                .thenReturn(true);
        EffectiveConfigService config = new EffectiveConfigService(properties, new RemoteConfigParser());
        RemoteConfigSyncService sync = new RemoteConfigSyncService(properties, webdav, config);

        sync.sync();

        org.mockito.ArgumentCaptor<byte[]> template = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(webdav).createRemoteConfigIfMissing(eq("_config"), eq("config.txt"), template.capture());
        String text = new String(template.getValue(), StandardCharsets.UTF_8);
        assertTrue(text.contains("# Nachtruhe"));
        assertTrue(text.contains("refresh-interval-minutes = 30"));
    }

    @Test
    void unreachableNextcloudKeepsTheLastAppliedSnapshot() throws Exception {
        FrameProperties properties = properties();
        NextcloudWebDavClient webdav = mock(NextcloudWebDavClient.class);
        when(webdav.fetchRemoteConfig("_config", "config.txt", null, null))
                .thenThrow(new IOException("temporarily unavailable"));
        EffectiveConfigService config = new EffectiveConfigService(properties, new RemoteConfigParser());
        config.applyRemoteConfig("refresh-interval-minutes = 90\n");
        RemoteConfigSyncService sync = new RemoteConfigSyncService(properties, webdav, config);

        sync.sync();

        assertEquals(90, config.current().refreshIntervalMinutes());
    }

    private static EffectiveConfigService service() {
        return new EffectiveConfigService(properties(), new RemoteConfigParser());
    }

    private static FrameProperties properties() {
        return new FrameProperties(
                null, null, new FrameProperties.Camera(1024), 60_000, 30, 120, 10, null,
                new FrameProperties.Inbox(true, "_Import", "Familie", 10),
                new FrameProperties.Selection(false, new FrameProperties.Recency(true, 30, 50)),
                null,
                new FrameProperties.QuietHours(true, "23:00", "06:00"),
                new FrameProperties.Processing(800, 480, 0.45, 1.35, 1.0, 1.15, 0.92),
                new FrameProperties.SpeedQueue(true, 5, 0.5), null, null
        );
    }
}
