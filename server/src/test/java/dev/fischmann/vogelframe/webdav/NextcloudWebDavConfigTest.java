package dev.fischmann.vogelframe.webdav;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
class NextcloudWebDavConfigTest {

    @Test
    void deletingMissingFeedbackFileTreatsHttp404AsSuccess() throws Exception {
        assertDoesNotThrow(() -> NextcloudWebDavClient.validateRemoteConfigDeleteStatus(404));
    }

    @Test
    void deletingFeedbackFileReportsOtherHttpFailures() throws Exception {
        assertThrows(IOException.class, () -> NextcloudWebDavClient.validateRemoteConfigDeleteStatus(500));
    }
}
