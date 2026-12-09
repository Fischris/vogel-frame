package dev.fischmann.vogelframe.webdav;

import dev.fischmann.vogelframe.config.FrameProperties;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class NextcloudWebDavClient {

    public record RemoteFolder(String name, String href, int weight) {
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
        this.origin = URI.create(parsed.getScheme() + "://" + parsed.getAuthority());
        this.rootUri = URI.create(cleanUrl + "/remote.php/dav/files/" + nc.user() + "/" + cleanBase + "/");
        this.rootPath = normalizeDirPath(this.rootUri.getRawPath());

        String credentials = nc.user() + ":" + nc.password();
        this.authHeader = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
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
            Element resp = (Element) responses.item(i);
            String href = firstText(resp, "href");
            if (href == null || href.isBlank()) {
                continue;
            }
            String normHref = normalizeDirPath(href);
            if (normHref.equals(rootPath)) {
                continue;
            }
            if (resp.getElementsByTagNameNS(DAV_NS, "collection").getLength() == 0) {
                continue;
            }

            String folderName = extractLastSegment(normHref);
            if (folderName.startsWith("_") || folderName.startsWith(".")) {
                continue;
            }

            Matcher matcher = WEIGHT_PREFIX.matcher(folderName);
            int weight = matcher.matches() ? Integer.parseInt(matcher.group(1)) : defaultWeight;
            if (weight > 0) {
                folders.add(new RemoteFolder(folderName, normHref, weight));
            }
        }
        return folders;
    }

    public List<RemoteImage> listImages(RemoteFolder folder) throws IOException, InterruptedException {
        String body = """
                <?xml version="1.0" encoding="utf-8"?>
                <d:propfind xmlns:d="DAV:">
                    <d:prop><d:resourcetype/><d:getlastmodified/><d:getetag/></d:prop>
                </d:propfind>
                """;
        Document doc = propfind(origin.resolve(folder.href()), body);
        NodeList responses = doc.getElementsByTagNameNS(DAV_NS, "response");
        List<RemoteImage> images = new ArrayList<>();

        for (int i = 0; i < responses.getLength(); i++) {
            Element resp = (Element) responses.item(i);
            String href = firstText(resp, "href");
            if (href == null || href.isBlank()) {
                continue;
            }
            if (normalizeDirPath(href).equals(folder.href())) {
                continue;
            }
            if (resp.getElementsByTagNameNS(DAV_NS, "collection").getLength() > 0) {
                continue;
            }

            String filename = extractLastSegment(href);
            if (!hasImageExtension(filename)) {
                continue;
            }

            String rawEtag = firstText(resp, "getetag");
            String etag = rawEtag == null ? "" : rawEtag.replace("\"", "").trim();
            Instant lastModified = parseHttpDate(firstText(resp, "getlastmodified"));

            images.add(new RemoteImage(filename, href, etag, lastModified, folder.name()));
        }
        return images;
    }

    public byte[] downloadImage(RemoteImage image) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(origin.resolve(image.href()))
                .GET()
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", authHeader)
                .header("User-Agent", "vogel-frame-server/1.0")
                .build();
        return sendWithRetry(req);
    }

    private Document propfind(URI uri, String xmlBody) throws IOException, InterruptedException {

        HttpRequest req = HttpRequest.newBuilder(uri)
                .method("PROPFIND", HttpRequest.BodyPublishers.ofString(xmlBody, StandardCharsets.UTF_8))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", authHeader)
                .header("Depth", "1")
                .header("Content-Type", "application/xml; charset=utf-8")
                .header("User-Agent", "vogel-frame-server/1.0")
                .build();

        byte[] content = sendWithRetry(req);
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(content));
        } catch (Exception exc) {
            throw new IOException("Ungültige WebDAV-XML-Antwort von " + uri, exc);
        }
    }

    private byte[] sendWithRetry(HttpRequest request) throws IOException, InterruptedException {
        IOException lastError = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                HttpResponse<byte[]> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
                int code = resp.statusCode();
                if (code >= 200 && code < 300) {
                    return resp.body();
                }
                throw new IOException("WebDAV HTTP " + code + " bei " + request.uri());
            } catch (IOException exc) {
                lastError = exc;
                if (attempt < 2) {
                    Thread.sleep(500);
                }
            }
        }
        throw lastError;
    }

    private static String firstText(Element parent, String localName) {
        NodeList list = parent.getElementsByTagNameNS(DAV_NS, localName);
        return list.getLength() > 0 ? list.item(0).getTextContent() : null;
    }

    private static String normalizeDirPath(String path) {
        return path.replaceAll("/+$", "") + "/";
    }

    private static String extractLastSegment(String rawHref) {
        String decoded = URI.create(rawHref).getPath().replaceAll("/+$", "");
        int idx = decoded.lastIndexOf('/');
        return idx >= 0 ? decoded.substring(idx + 1) : decoded;
    }

    private static boolean hasImageExtension(String filename) {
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