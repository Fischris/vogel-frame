package dev.fischmann.vogelframe.webdav;

import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;

import java.io.IOException;
import java.util.List;

public interface InboxWebDav {
    List<RemoteImage> listInboxFiles(String sourceFolder) throws IOException, InterruptedException;

    byte[] downloadImage(RemoteImage image) throws IOException, InterruptedException;

    String uploadInboxFile(String targetFolderEndsWith, String filename, byte[] bytes)
            throws IOException, InterruptedException;

    void deleteInboxFile(String sourceFolder, RemoteImage file) throws IOException, InterruptedException;
}
