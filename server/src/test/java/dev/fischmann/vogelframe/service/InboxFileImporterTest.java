package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.image.Spectra6ImagePipeline;
import dev.fischmann.vogelframe.webdav.InboxWebDav;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class InboxFileImporterTest {

    @Test
    void sanitizesNamesAndAddsBerlinTimestamp() {
        String result = InboxFileImporter.sanitizedTargetFilename(
                "../family photo.png", Instant.parse("2024-01-01T00:00:00Z"));
        check(result.equals("20240101-010000_family_photo.png"), "unexpected sanitized filename: " + result);
        check(!result.contains("..") && result.length() <= 120, "unsafe or oversized target filename");
    }

    @Test
    void remembersInvalidImagesBetweenCycles() {
        FakeWebDav webdav = new FakeWebDav(new byte[]{1, 2, 3});
        InboxFileImporter importer = importer(webdav);

        importer.importAvailableFiles();
        importer.importAvailableFiles();

        check(webdav.downloadCount == 1, "invalid image was downloaded more than once");
        check(webdav.events.stream().noneMatch(event -> event.equals("put") || event.equals("delete")),
                "invalid image was uploaded or deleted");
    }

    @Test
    void uploadsBeforeDeletingAndKeepsSourceWhenUploadFails() throws Exception {
        FakeWebDav successful = new FakeWebDav(pngBytes());
        List<String> importedPaths = importer(successful).importAvailableFiles();
        check(importedPaths.size() == 1 && importedPaths.getFirst().startsWith("/Familie/"),
                "successful upload was not returned for the speed queue");
        check(successful.events.indexOf("put") >= 0
                        && successful.events.indexOf("put") < successful.events.indexOf("delete"),
                "source was deleted before successful upload");

        FakeWebDav failing = new FakeWebDav(pngBytes());
        failing.failUpload = true;
        importer(failing).importAvailableFiles();
        check(!failing.events.contains("delete"), "source was deleted after failed upload");
    }

    private static InboxFileImporter importer(FakeWebDav webdav) {
        FrameProperties properties = new FrameProperties(
                null, null, new FrameProperties.Camera(1024), 0, 0, 0, 0, null,
                new FrameProperties.Inbox(true, "_Import", "Familie", 10),
                selection(),
                null, null, null, null, null, null
        );
        return new InboxFileImporter(properties, webdav, new Spectra6ImagePipeline());
    }

    private static FrameProperties.Selection selection() {
        return new FrameProperties.Selection(
                new FrameProperties.Recency(true, 30, 50)
        );
    }

    private static byte[] pngBytes() throws IOException {
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        image.flush();
        return output.toByteArray();
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeWebDav implements InboxWebDav {
        private final byte[] bytes;
        private final List<String> events = new ArrayList<>();
        private int downloadCount;
        private boolean failUpload;
        private String inboxFilename = "photo.png";

        private FakeWebDav(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public List<RemoteImage> listInboxFiles(String sourceFolder) {
            events.add("list");
            return List.of(new RemoteImage(inboxFilename, "/source/" + inboxFilename, "etag-1", Instant.EPOCH, sourceFolder));
        }

        @Override
        public byte[] downloadImage(RemoteImage image) {
            events.add("get");
            downloadCount++;
            return bytes;
        }

        @Override
        public String uploadInboxFile(String targetFolder, String filename, byte[] bytes) throws IOException {
            events.add("put");
            if (failUpload) {
                throw new IOException("simulated upload failure");
            }
            return "/" + targetFolder + "/" + filename;
        }

        @Override
        public void deleteInboxFile(String sourceFolder, RemoteImage file) {
            events.add("delete");
        }
    }
}
