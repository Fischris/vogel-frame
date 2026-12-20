package dev.fischmann.vogelframe.web;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.model.BirdCapture;
import dev.fischmann.vogelframe.service.BirdCaptureService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/camera")
public class CameraController {
    public record CaptureResponse(UUID id, String deviceId, Instant capturedAt, long sizeBytes,
                                  String sha256, String analysisStatus) {
    }

    private final TokenAuth auth;
    private final FrameProperties properties;
    private final BirdCaptureService captures;

    public CameraController(TokenAuth auth, FrameProperties properties, BirdCaptureService captures) {
        this.auth = auth;
        this.properties = properties;
        this.captures = captures;
    }

    @PostMapping(value = "/captures", consumes = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<CaptureResponse> uploadRaw(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
            @RequestHeader(value = "X-Trigger-Reason", required = false) String triggerReason,
            @RequestHeader(value = "X-Wifi-Rssi", required = false) String wifiRssi,
            @RequestHeader(value = "X-Battery-Mv", required = false) String batteryMv,
            HttpServletRequest request
    ) throws IOException {
        auth.verifyCameraBearer(authorization);
        return persist(authorization, deviceId, triggerReason, wifiRssi, batteryMv, request.getInputStream());
    }

    @PostMapping(value = "/captures", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<CaptureResponse> uploadMultipart(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
            @RequestHeader(value = "X-Trigger-Reason", required = false) String triggerReason,
            @RequestHeader(value = "X-Wifi-Rssi", required = false) String wifiRssi,
            @RequestHeader(value = "X-Battery-Mv", required = false) String batteryMv,
            @RequestPart("image") MultipartFile image
    ) throws IOException {
        auth.verifyCameraBearer(authorization);
        return persist(authorization, deviceId, triggerReason, wifiRssi, batteryMv, image.getInputStream());
    }

    @PostMapping("/captures")
    public ResponseEntity<Void> unsupportedUploadType(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization
    ) {
        auth.verifyCameraBearer(authorization);
        throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Content-Type muss image/jpeg oder multipart/form-data sein");
    }

    @GetMapping("/captures")
    public List<CaptureResponse> latestCaptures(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(defaultValue = "20") int limit
    ) {
        auth.verifyBearer(authorization);
        if (limit < 1 || limit > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit muss zwischen 1 und 100 liegen");
        }
        return captures.latest(limit).stream().map(CameraController::response).toList();
    }

    @GetMapping(value = "/captures/{id}/image", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> image(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable UUID id
    ) {
        auth.verifyBearer(authorization);
        byte[] image = captures.image(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).body(image);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Void> uploadTooLarge(MaxUploadSizeExceededException exception) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
    }

    private ResponseEntity<CaptureResponse> persist(
            String authorization,
            String deviceHeader,
            String triggerHeader,
            String wifiHeader,
            String batteryHeader,
            InputStream body
    ) throws IOException {
        auth.verifyCameraBearer(authorization);
        int maxBytes = properties.camera().maxUploadBytes();
        byte[] bytes;
        try (InputStream input = body) {
            bytes = input.readNBytes(maxBytes + 1);
        }
        if (bytes.length > maxBytes) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Upload überschreitet das Größenlimit");
        }
        if (bytes.length < 3 || (bytes[0] & 0xff) != 0xff || (bytes[1] & 0xff) != 0xd8
                || (bytes[2] & 0xff) != 0xff) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Upload ist kein JPEG");
        }

        String deviceId = optionalText(deviceHeader, "unknown", 128, "X-Device-Id");
        String trigger = optionalText(triggerHeader, "PIR", 32, "X-Trigger-Reason");
        Integer rssi = optionalInteger(wifiHeader, "X-Wifi-Rssi");
        Integer battery = optionalInteger(batteryHeader, "X-Battery-Mv");
        if (rssi != null && (rssi < -127 || rssi > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "X-Wifi-Rssi muss zwischen -127 und 0 liegen");
        }
        if (battery != null && (battery < 0 || battery > 10_000)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "X-Battery-Mv muss zwischen 0 und 10000 liegen");
        }
        Instant capturedAt = Instant.now();
        String sha256 = sha256(bytes);
        UUID id = UUID.randomUUID();
        BirdCapture capture = new BirdCapture(id, deviceId, capturedAt, MediaType.IMAGE_JPEG_VALUE,
                bytes.length, sha256, trigger, rssi, battery);
        captures.save(capture, bytes);
        return ResponseEntity.status(HttpStatus.CREATED).body(response(capture));
    }

    private static CaptureResponse response(BirdCapture capture) {
        return new CaptureResponse(capture.getId(), capture.getDeviceId(), capture.getCapturedAt(),
                capture.getFileSizeBytes(), capture.getSha256(), capture.getAnalysisStatus());
    }

    private static String optionalText(String value, String defaultValue, int maxLength, String header) {
        String result = value == null || value.isBlank() ? defaultValue : value.trim();
        if (result.length() > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, header + " ist zu lang");
        }
        return result;
    }

    private static Integer optionalInteger(String value, String header) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, header + " muss eine Ganzzahl sein");
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 ist nicht verfügbar", exception);
        }
    }
}
