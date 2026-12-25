package dev.fischmann.vogelframe.webdav;

import dev.fischmann.vogelframe.config.FrameProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class NextcloudWebDavClient implements InboxWebDav {

    private static final Logger log = LoggerFactory.getLogger(NextcloudWebDavClient.class);

    public record RemoteFolder(String name, String href, int weight) {
    }

    public record RemoteConfigFile(boolean exists, boolean changed, String etag, String lastModified, byte[] content) {
    }

    public record RemoteImage(
            String name,
            String href,
            String etag,
            Instant lastModified,
            String folderName
    ) {
        public String uid() {
            return href + "::" + etag;
        }
    }

    private static final String DAV_NS = "DAV:";
    private static final Set<String> IMAGE_EXTENSIONS = Set.of(".jpg", ".jpeg", ".png", ".webp", ".bmp");
    private static final Pattern WEIGHT_PREFIX = Pattern.compile("^(\\d+)_(.+)$");
    private static final int MAX_IMAGE_DOWNLOAD_BYTES = 30 * 1024 * 1024;
    private static final int MAX_WEBDAV_RESPONSE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_WEBDAV_RESPONSES = 10_000;
    private static final int MAX_FOLDERS = 1_000;
    private static final int MAX_FOLDER_WEIGHT = 1_000;
    private static final int MAX_DAV_PATH_LENGTH = 1_024;

    private final HttpClient httpClient;
    private final URI origin;
    private final URI rootUri;
    private final String rootPath;
    private final String authHeader;

    public NextcloudWebDavClient(FrameProperties props) {
        FrameProperties.Nextcloud nc = props.nextcloud();
        String cleanUrl = nc.url().replaceAll("/+$", "");
        String cleanBase = nc.basePath().replaceAll("^/+|/+$", "");

        URI parsed = URI.create(cleanUrl);
        if (!"https".equalsIgnoreCase(parsed.getScheme())
                || parsed.getHost() == null
                || parsed.getUserInfo() != null
                || parsed.getQuery() != null
                || parsed.getFragment() != null) {
            throw new IllegalArgumentException("NEXTCLOUD_URL muss eine HTTPS-URL ohne Userinfo, Query oder Fragment sein.");
        }
        this.origin = URI.create(parsed.getScheme() + "://" + parsed.getRawAuthority());
        this.rootUri = URI.create(cleanUrl + "/remote.php/dav/files/" + nc.user() + "/" + cleanBase + "/");
        this.rootPath = normalizeDirPath(this.rootUri.getPath());

        String credentials = nc.user() + ":" + nc.password();
        this.authHeader = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public List<RemoteFolder> listFolders(int defaultWeight) throws IOException, InterruptedException {
        String body = """
                <?xml version="1.0" encoding="utf-8"?>
                <d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>
                """;
        Document doc = propfind(rootUri, body);
        NodeList responses = doc.getElementsByTagNameNS(DAV_NS, "response");
        List<RemoteFolder> folders = new ArrayList<>();

        for (int i = 0; i < responses.getLength(); i++) {
            if (i >= MAX_WEBDAV_RESPONSES) {
                throw new IOException("Zu viele WebDAV-Einträge in der Ordnerantwort.");
            }
            Element resp = (Element) responses.item(i);
            String href = firstText(resp, "href");
            if (href == null || href.isBlank()) {
                continue;
            }
            URI target = resolveDavHref(href);
            String decodedPath = normalizeDirPath(target.getPath());
            if (decodedPath.equals(rootPath)) {
                continue;
            }
            if (resp.getElementsByTagNameNS(DAV_NS, "collection").getLength() == 0) {
                continue;
            }

            String folderName = extractLastSegment(target);
            if (folderName.startsWith("_") || folderName.startsWith(".")) {
                continue;
            }

            Matcher matcher = WEIGHT_PREFIX.matcher(folderName);
            int weight = Math.min(defaultWeight, MAX_FOLDER_WEIGHT);
            if (matcher.matches()) {
                try {
                    weight = Math.min(Integer.parseInt(matcher.group(1)), MAX_FOLDER_WEIGHT);
                } catch (NumberFormatException exc) {
                    log.warn("Ungültiges Gewichtspräfix im WebDAV-Ordner '{}'; Ordner wird übersprungen.", folderName);
                    continue;
                }
            }
            if (weight > 0) {
                folders.add(new RemoteFolder(folderName, normalizeDirPath(target.getRawPath()), weight));
                if (folders.size() > MAX_FOLDERS) {
                    throw new IOException("Zu viele WebDAV-Ordner.");
                }
            }
        }
        return folders;
    }

    public RemoteConfigFile fetchRemoteConfig(
            String folder,
            String filename,
            String etag,
            String lastModified
    ) throws IOException, InterruptedException {
        URI target = fileUri(folder, filename);
        HttpRequest.Builder request = HttpRequest.newBuilder(target)
                .GET()
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", authHeader)
                .header("User-Agent", "vogel-frame-server/1.0");
        if (etag != null && !etag.isBlank()) {
            request.header("If-None-Match", etag);
        } else if (lastModified != null && !lastModified.isBlank()) {
            request.header("If-Modified-Since", lastModified);
        }
        HttpResponse<byte[]> response = httpClient.send(request.build(), limitedBodyHandler(MAX_WEBDAV_RESPONSE_BYTES));
        int status = response.statusCode();
        if (status == 304) {
            return new RemoteConfigFile(true, false, etag, lastModified, new byte[0]);
        }
        if (status == 404) {
            return new RemoteConfigFile(false, true, null, null, new byte[0]);
        }
        if (status < 200 || status >= 300) {
            throw new IOException("WebDAV HTTP " + status + " beim Lesen der Remote-Konfiguration.");
        }
        String responseEtag = response.headers().firstValue("ETag").orElse(null);
        String responseModified = response.headers().firstValue("Last-Modified").orElse(null);
        return new RemoteConfigFile(true, true, responseEtag, responseModified, response.body());
    }

    public boolean createRemoteConfigIfMissing(String folder, String filename, byte[] content)
            throws IOException, InterruptedException {
        URI folderTarget = folderUri(folder);
        HttpRequest createFolder = HttpRequest.newBuilder(folderTarget)
                .method("MKCOL", HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", authHeader)
                .header("User-Agent", "vogel-frame-server/1.0")
                .build();
        int folderStatus = httpClient.send(createFolder, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (folderStatus != 201 && folderStatus != 405) {
            throw new IOException("WebDAV MKCOL fehlgeschlagen (HTTP " + folderStatus + ").");
        }
        int status = put(fileUri(folder, filename), content);
        if (status == 412) {
            return false;
        }
        if (status != 201 && status != 204) {
            throw new IOException("WebDAV PUT für Remote-Konfiguration fehlgeschlagen (HTTP " + status + ").");
        }
        return true;
    }

    public void writeRemoteConfigFile(String folder, String filename, byte[] content)
            throws IOException, InterruptedException {
        int status = put(fileUri(folder, filename), content, false);
        if (status != 200 && status != 201 && status != 204) {
            throw new IOException("WebDAV PUT für Remote-Konfigurationsmeldung fehlgeschlagen (HTTP " + status + ").");
        }
    }

    public void deleteRemoteConfigFile(String folder, String filename) throws IOException, InterruptedException {
        URI target = fileUri(folder, filename);
        HttpRequest request = HttpRequest.newBuilder(target)
                .DELETE()
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", authHeader)
                .header("User-Agent", "vogel-frame-server/1.0")
                .build();
        int status = httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        validateRemoteConfigDeleteStatus(status);
    }

    static void validateRemoteConfigDeleteStatus(int status) throws IOException {
        if (status != 404 && (status < 200 || status >= 300)) {
            throw new IOException("WebDAV DELETE der Remote-Konfigurationsmeldung fehlgeschlagen (HTTP " + status + ").");
        }
    }

    public List<RemoteImage> listImages(RemoteFolder folder, int maxImages) throws IOException, InterruptedException {
        String body = """
                <?xml version="1.0" encoding="utf-8"?>
                <d:propfind xmlns:d="DAV:">
                    <d:prop><d:resourcetype/><d:getlastmodified/><d:getetag/></d:prop>
                </d:propfind>
                """;
        URI folderUri = resolveDavHref(folder.href());
        String folderPath = normalizeDirPath(folderUri.getPath());
        Document doc = propfind(folderUri, body);
        NodeList responses = doc.getElementsByTagNameNS(DAV_NS, "response");
        List<RemoteImage> images = new ArrayList<>();

        for (int i = 0; i < responses.getLength(); i++) {
            if (i >= MAX_WEBDAV_RESPONSES) {
                throw new IOException("Zu viele WebDAV-Einträge in der Bildantwort.");
            }
            Element resp = (Element) responses.item(i);
            String href = firstText(resp, "href");
            if (href == null || href.isBlank()) {
                continue;
            }
            URI target = resolveDavHref(href);
            if (normalizeDirPath(target.getPath()).equals(folderPath)) {
                continue;
            }
            if (!target.getPath().startsWith(folderPath)) {
                throw new IOException("WebDAV-Bild verweist außerhalb des abgefragten Ordners.");
            }
            if (resp.getElementsByTagNameNS(DAV_NS, "collection").getLength() > 0) {
                continue;
            }

            String filename = extractLastSegment(target);
            if (!hasImageExtension(filename)) {
                continue;
            }

            String rawEtag = firstText(resp, "getetag");
            if (rawEtag != null && rawEtag.length() > 256) {
                throw new IOException("WebDAV-ETag überschreitet das Größenlimit.");
            }
            String etag = rawEtag == null ? "" : rawEtag.replace("\"", "").trim();
            Instant lastModified = parseHttpDate(firstText(resp, "getlastmodified"));

            if (images.size() >= maxImages) {
                throw new IOException("Zu viele WebDAV-Bilder insgesamt.");
            }
            images.add(new RemoteImage(filename, target.getRawPath(), etag, lastModified, folder.name()));
        }
        return images;
    }

    @Override
    public byte[] downloadImage(RemoteImage image) throws IOException, InterruptedException {
        URI target = resolveDavHref(image.href());
        HttpRequest req = HttpRequest.newBuilder(target)
                .GET()
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", authHeader)
                .header("User-Agent", "vogel-frame-server/1.0")
                .build();
        try {
            return sendWithRetry(req, MAX_IMAGE_DOWNLOAD_BYTES);
        } catch (ResponseTooLargeException exc) {
            throw new ImageDownloadTooLargeException(exc.getMessage(), exc);
        }
    }

    @Override
    public List<RemoteImage> listInboxFiles(String sourceFolder) throws IOException, InterruptedException {
        URI sourceUri = folderUri(sourceFolder);
        String sourcePath = normalizeDirPath(sourceUri.getPath());
        String body = """
                <?xml version="1.0" encoding="utf-8"?>
                <d:propfind xmlns:d="DAV:">
                    <d:prop><d:resourcetype/><d:getlastmodified/><d:getetag/></d:prop>
                </d:propfind>
                """;
        Document doc = propfind(sourceUri, body, true);
        if (doc == null) {
            return List.of();
        }

        NodeList responses = doc.getElementsByTagNameNS(DAV_NS, "response");
        List<RemoteImage> files = new ArrayList<>();
        for (int i = 0; i < responses.getLength(); i++) {
            if (i >= MAX_WEBDAV_RESPONSES) {
                throw new IOException("Zu viele WebDAV-Einträge in der Inbox-Antwort.");
            }
            Element resp = (Element) responses.item(i);
            String href = firstText(resp, "href");
            if (href == null || href.isBlank()) {
                continue;
            }
            URI target = resolveDavHref(href);
            String path = target.getPath();
            if (normalizeDirPath(path).equals(sourcePath)) {
                continue;
            }
            if (!path.startsWith(sourcePath)) {
                throw new IOException("WebDAV-Inbox-Eintrag verweist außerhalb des Quellordners.");
            }
            String relativePath = path.substring(sourcePath.length());
            if (relativePath.isBlank() || relativePath.contains("/")
                    || resp.getElementsByTagNameNS(DAV_NS, "collection").getLength() > 0) {
                continue;
            }

            String rawEtag = firstText(resp, "getetag");
            if (rawEtag != null && rawEtag.length() > 256) {
                throw new IOException("WebDAV-ETag überschreitet das Größenlimit.");
            }
            String etag = rawEtag == null ? "" : rawEtag.replace("\"", "").trim();
            files.add(new RemoteImage(
                    extractLastSegment(target),
                    target.getRawPath(),
                    etag,
                    parseHttpDate(firstText(resp, "getlastmodified")),
                    sourceFolder
            ));
        }
        return files;
    }

    @Override
    public String uploadInboxFile(String targetFolderEndsWith, String filename, byte[] bytes)
            throws IOException, InterruptedException {
        String targetFolder = resolveFolderEndingWith(targetFolderEndsWith);
        return uploadToFolder(targetFolder, filename, bytes);
    }

    private String uploadToFolder(String targetFolder, String filename, byte[] bytes)
            throws IOException, InterruptedException {
        URI target = fileUri(targetFolder, filename);
        int status = put(target, bytes);
        if (status == 412) {
            target = fileUri(targetFolder, addCollisionSuffix(filename));
            status = put(target, bytes);
        }
        if (status != 201 && status != 204) {
            throw new IOException("WebDAV PUT fehlgeschlagen (HTTP " + status + ").");
        }
        return target.getRawPath();
    }

    private String resolveFolderEndingWith(String folderNameEnding) throws IOException, InterruptedException {
        if (folderNameEnding == null || !folderNameEnding.matches("[A-Za-z0-9._-]{1,128}")
                || folderNameEnding.contains("..")) {
            throw new IOException("Ungültiges Suffix für den Nextcloud-Zielordner.");
        }
        List<RemoteFolder> matches = listFolders(1).stream()
                .filter(folder -> folder.name().endsWith(folderNameEnding))
                .toList();
        if (matches.size() != 1) {
            throw new IOException(matches.isEmpty()
                    ? "Kein Nextcloud-Zielordner mit dem konfigurierten Suffix gefunden."
                    : "Mehrere Nextcloud-Zielordner passen auf das konfigurierte Suffix.");
        }
        return matches.getFirst().name();
    }

    @Override
    public void deleteInboxFile(String sourceFolder, RemoteImage file) throws IOException, InterruptedException {
        URI folderUri = folderUri(sourceFolder);
        String folderPath = normalizeDirPath(folderUri.getPath());
        URI target = resolveDavHref(file.href());
        String path = target.getPath();
        if (!path.startsWith(folderPath) || path.substring(folderPath.length()).isBlank()
                || path.substring(folderPath.length()).contains("/")
                || path.endsWith("/")) {
            throw new IOException("WebDAV-DELETE verweigert: Datei liegt nicht direkt im Inbox-Quellordner.");
        }
        HttpRequest request = HttpRequest.newBuilder(target)
                .DELETE()
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", authHeader)
                .header("User-Agent", "vogel-frame-server/1.0")
                .build();
        int status = httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (!((status >= 200 && status < 300) || status == 404)) {
            throw new IOException("WebDAV DELETE fehlgeschlagen (HTTP " + status + ").");
        }
    }

    private int put(URI target, byte[] bytes) throws IOException, InterruptedException {
        return put(target, bytes, true);
    }

    private int put(URI target, byte[] bytes, boolean createOnly) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(target)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", authHeader)
                .header("Content-Type", "application/octet-stream")
                .header("User-Agent", "vogel-frame-server/1.0");
        if (createOnly) {
            request.header("If-None-Match", "*");
        }
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private URI folderUri(String folderName) throws IOException {
        if (folderName == null || !folderName.matches("[A-Za-z0-9._-]{1,128}")
                || folderName.equals(".") || folderName.equals("..") || folderName.contains("..")) {
            throw new IOException("Ungültiger Nextcloud-Ordnername.");
        }
        return resolveDavHref(newUri(rootPath + folderName + "/").toString());
    }

    private URI fileUri(String folderName, String filename) throws IOException {
        if (filename == null || !filename.matches("[A-Za-z0-9._-]{1,120}")
                || filename.contains("..") || filename.startsWith(".") || filename.endsWith(".")) {
            throw new IOException("Ungültiger Nextcloud-Dateiname.");
        }
        URI folder = folderUri(folderName);
        return resolveDavHref(newUri(folder.getPath() + filename).toString());
    }

    private URI newUri(String path) throws IOException {
        try {
            return new URI(origin.getScheme(), origin.getUserInfo(), origin.getHost(), origin.getPort(),
                    path, null, null);
        } catch (java.net.URISyntaxException exc) {
            throw new IOException("Ungültiger Nextcloud-WebDAV-Pfad.", exc);
        }
    }

    private static String addCollisionSuffix(String filename) {
        int dot = filename.lastIndexOf('.');
        String suffix = "_" + UUID.randomUUID().toString().substring(0, 8);
        String extension = dot > 0 ? filename.substring(dot) : "";
        String base = dot > 0 ? filename.substring(0, dot) : filename;
        int maxBaseLength = 120 - suffix.length() - extension.length();
        if (base.length() > maxBaseLength) {
            base = base.substring(0, maxBaseLength);
        }
        return base + suffix + extension;
    }

    private Document propfind(URI uri, String xmlBody) throws IOException, InterruptedException {
        return propfind(uri, xmlBody, false);
    }

    private Document propfind(URI uri, String xmlBody, boolean allowNotFound)
            throws IOException, InterruptedException {

        URI target = resolveDavHref(uri.toString());
        HttpRequest req = HttpRequest.newBuilder(target)
                .method("PROPFIND", HttpRequest.BodyPublishers.ofString(xmlBody, StandardCharsets.UTF_8))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", authHeader)
                .header("Depth", "1")
                .header("Content-Type", "application/xml; charset=utf-8")
                .header("User-Agent", "vogel-frame-server/1.0")
                .build();

        byte[] content;
        try {
            content = sendWithRetry(req, MAX_WEBDAV_RESPONSE_BYTES, allowNotFound);
        } catch (NotFoundException exc) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "64");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/elementAttributeLimit", "1000");
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(content));
        } catch (Exception exc) {
            throw new IOException("Ungültige WebDAV-XML-Antwort von " + target, exc);
        }
    }

    private byte[] sendWithRetry(HttpRequest request, int maxBytes) throws IOException, InterruptedException {
        return sendWithRetry(request, maxBytes, false);
    }

    private byte[] sendWithRetry(HttpRequest request, int maxBytes, boolean allowNotFound)
            throws IOException, InterruptedException {
        IOException lastError = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                HttpResponse<byte[]> resp = httpClient.send(request, limitedBodyHandler(maxBytes));
                int code = resp.statusCode();
                if (allowNotFound && code == 404) {
                    throw new NotFoundException();
                }
                if (code >= 200 && code < 300) {
                    return resp.body();
                }
                throw new IOException("WebDAV HTTP " + code + " bei " + request.uri());
            } catch (IOException exc) {
                if (exc instanceof NotFoundException) {
                    throw exc;
                }
                ResponseTooLargeException sizeException = findSizeException(exc);
                if (sizeException != null) {
                    throw sizeException;
                }
                lastError = exc;
                if (attempt < 2) {
                    Thread.sleep(500);
                }
            }
        }
        throw lastError;
    }

    private static final class NotFoundException extends IOException {
    }

    public static final class ImageDownloadTooLargeException extends IOException {
        public ImageDownloadTooLargeException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private URI resolveDavHref(String href) throws IOException {
        URI reference;
        try {
            reference = URI.create(href.trim());
        } catch (IllegalArgumentException exc) {
            throw new IOException("Ungültiger WebDAV-href.", exc);
        }
        if (reference.isOpaque() || reference.getUserInfo() != null
                || reference.getQuery() != null || reference.getFragment() != null) {
            throw new IOException("WebDAV-href enthält unzulässige URI-Komponenten.");
        }
        String referencePath = reference.getPath();
        if (referencePath != null) {
            for (String segment : referencePath.split("/")) {
                if (segment.equals(".") || segment.equals("..")) {
                    throw new IOException("WebDAV-href enthält ein Pfad-Traversal-Segment.");
                }
            }
        }

        URI target = origin.resolve(reference).normalize();
        if (!"https".equalsIgnoreCase(target.getScheme())
                || !origin.getHost().equalsIgnoreCase(target.getHost())
                || effectivePort(origin) != effectivePort(target)
                || target.getUserInfo() != null
                || target.getPath() == null
                || target.getPath().contains("\\")
                || target.getRawPath().length() > MAX_DAV_PATH_LENGTH) {
            throw new IOException("WebDAV-href verweist außerhalb des Nextcloud-Ursprungs.");
        }

        String decodedPath = target.getPath();
        for (String segment : decodedPath.split("/")) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new IOException("WebDAV-href enthält ein Pfad-Traversal-Segment.");
            }
        }
        String normalizedPath = normalizeDirPath(decodedPath);
        if (!normalizedPath.equals(rootPath) && !normalizedPath.startsWith(rootPath)) {
            throw new IOException("WebDAV-href verweist außerhalb des konfigurierten DAV-Verzeichnisses.");
        }
        return target;
    }

    private static HttpResponse.BodyHandler<byte[]> limitedBodyHandler(int maxBytes) {
        return responseInfo -> new LimitedBodySubscriber(
                maxBytes,
                responseInfo.headers().firstValueAsLong("Content-Length").orElse(-1)
        );
    }

    private static ResponseTooLargeException findSizeException(Throwable throwable) {
        for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
            if (cause instanceof ResponseTooLargeException tooLarge) {
                return tooLarge;
            }
        }
        return null;
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() == -1 ? 443 : uri.getPort();
    }

    private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final int maxBytes;
        private final long contentLength;
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private Flow.Subscription subscription;

        private LimitedBodySubscriber(int maxBytes, long contentLength) {
            this.maxBytes = maxBytes;
            this.contentLength = contentLength;
        }

        @Override
        public CompletableFuture<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            if (contentLength > maxBytes) {
                subscription.cancel();
                body.completeExceptionally(
                        new ResponseTooLargeException("WebDAV-Antwort überschreitet das Größenlimit.")
                );
                return;
            }
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                int remaining = buffer.remaining();
                if (remaining > maxBytes - output.size()) {
                    subscription.cancel();
                    body.completeExceptionally(
                            new ResponseTooLargeException("WebDAV-Antwort überschreitet das Größenlimit.")
                    );
                    return;
                }
                byte[] chunk = new byte[remaining];
                buffer.get(chunk);
                output.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) {
            body.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            body.complete(output.toByteArray());
        }
    }

    private static final class ResponseTooLargeException extends IOException {
        private ResponseTooLargeException(String message) {
            super(message);
        }
    }

    private static String firstText(Element parent, String localName) {
        NodeList list = parent.getElementsByTagNameNS(DAV_NS, localName);
        return list.getLength() > 0 ? list.item(0).getTextContent() : null;
    }

    private static String normalizeDirPath(String path) {
        return path.replaceAll("/+$", "") + "/";
    }

    private static String extractLastSegment(URI uri) {
        String decoded = uri.getPath().replaceAll("/+$", "");
        int idx = decoded.lastIndexOf('/');
        return idx >= 0 ? decoded.substring(idx + 1) : decoded;
    }

    public static boolean hasImageExtension(String filename) {
        if (filename == null) {
            return false;
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0) {
            return false;
        }
        return IMAGE_EXTENSIONS.contains(filename.substring(dot).toLowerCase(Locale.ROOT));
    }

    private static Instant parseHttpDate(String text) {
        if (text == null || text.isBlank()) {
            return Instant.EPOCH;
        }
        try {
            return ZonedDateTime.parse(text.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (Exception ignored) {
            return Instant.EPOCH;
        }
    }
}