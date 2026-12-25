package dev.fischmann.vogelframe.web;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.model.BirdCapture;
import dev.fischmann.vogelframe.service.BirdCaptureService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CameraControllerTest {
    private static final String CAMERA_AUTH = "Bearer camera-only";

    @Test
    void acceptsRawJpegWithCameraTokenAndReturnsCreatedMetadata() throws Exception {
        BirdCaptureService service = mock(BirdCaptureService.class);
        CameraController controller = controller(service, 1024);
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x01};
        HttpServletRequest request = request(jpeg);

        var response = controller.uploadRaw(CAMERA_AUTH, "unit-1", "PIR", "-62", "3900", request);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals("unit-1", response.getBody().deviceId());
        assertEquals(jpeg.length, response.getBody().sizeBytes());
        assertEquals("PENDING", response.getBody().analysisStatus());
        verify(service).save(any(BirdCapture.class), eq(jpeg));
    }

    @Test
    void rejectsWrongTokenAndNonJpegAndOversizedBody() throws Exception {
        CameraController controller = controller(mock(BirdCaptureService.class), 3);
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};

        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> controller.uploadRaw("Bearer wrong", null, null, null, null, request(jpeg)))
                .getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> controller.uploadRaw(CAMERA_AUTH, null, null, null, null,
                        request(new byte[]{1, 2, 3}))).getStatusCode());
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, assertThrows(ResponseStatusException.class,
                () -> controller.uploadRaw(CAMERA_AUTH, null, null, null, null,
                        request(new byte[]{1, 2, 3, 4}))).getStatusCode());
    }

    @Test
    void diagnosticImageReturnsStoredBytes() {
        BirdCaptureService service = mock(BirdCaptureService.class);
        CameraController controller = controller(service, 1024);
        UUID id = UUID.randomUUID();
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};
        when(service.image(id)).thenReturn(Optional.of(jpeg));

        var response = controller.image("Bearer api-only", id);

        assertArrayEquals(jpeg, response.getBody());
        assertEquals(MediaType.IMAGE_JPEG, response.getHeaders().getContentType());
        verify(service).image(id);
    }

    @Test
    void acceptsMultipartImagePartAndUsesNormalApiTokenForDiagnostics() throws Exception {
        BirdCaptureService service = mock(BirdCaptureService.class);
        CameraController controller = controller(service, 1024);
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x02};
        MockMultipartFile image = new MockMultipartFile("image", "capture.jpg",
                MediaType.IMAGE_JPEG_VALUE, jpeg);

        assertEquals(HttpStatus.CREATED, controller.uploadMultipart(CAMERA_AUTH,
                "esp32", null, null, null, image).getStatusCode());
        assertEquals(0, controller.latestCaptures("Bearer api-only", 20).size());
        verify(service).latest(20);
    }

    @Test
    void missingCameraTokenDoesNotDisableApplicationButRejectsUpload() throws Exception {
        FrameProperties properties = properties("", 1024);
        CameraController controller = new CameraController(new TokenAuth(properties), properties,
                mock(BirdCaptureService.class));

        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> controller.uploadRaw(null, null, null, null, null,
                        request(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff}))).getStatusCode());
    }

    @Test
    void unsetApiTokenCannotAuthorizeAnEmptyBearer() {
        FrameProperties properties = new FrameProperties("", "", new FrameProperties.Camera(1024),
                0, 0, 0, 10, null,
                new FrameProperties.Inbox(true, "_Import", "Familie", 10),
                new FrameProperties.Selection(new FrameProperties.Recency(true, 30, 50)),
                null, null, null, null, null, null);

        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> new TokenAuth(properties).verifyBearer("Bearer ")).getStatusCode());
    }

    private static CameraController controller(BirdCaptureService service, int limit) {
        FrameProperties properties = properties("camera-only", limit);
        return new CameraController(new TokenAuth(properties), properties, service);
    }

    private static FrameProperties properties(String cameraToken, int limit) {
        return new FrameProperties("api-only", cameraToken, new FrameProperties.Camera(limit),
                0, 30, 0, 10, null,
                new FrameProperties.Inbox(true, "_Import", "Familie", 10),
                new FrameProperties.Selection(new FrameProperties.Recency(true, 30, 50)),
                null, null, null, null, null, null);
    }

    private static MockHttpServletRequest request(byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContentType(MediaType.IMAGE_JPEG_VALUE);
        request.setContent(body);
        return request;
    }
}
