package dev.fischmann.vogelframe.web;

import dev.fischmann.vogelframe.config.FrameProperties;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class CameraUploadAuthFilterTest {

    @Test
    void rejectsInvalidTokenBeforeContinuingFilterChain() throws ServletException, IOException {
        CameraUploadAuthFilter filter = new CameraUploadAuthFilter(new TokenAuth(properties("api", "camera")));
        MockHttpServletRequest request = uploadRequest();
        request.addHeader("Authorization", "Bearer api");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void returnsServiceUnavailableWhenCameraTokenIsNotConfigured() throws ServletException, IOException {
        CameraUploadAuthFilter filter = new CameraUploadAuthFilter(new TokenAuth(properties("api", "")));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(uploadRequest(), response, chain);

        assertEquals(503, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void allowsCameraTokenAndDoesNotFilterGetRequests() throws ServletException, IOException {
        CameraUploadAuthFilter filter = new CameraUploadAuthFilter(new TokenAuth(properties("api", "camera")));
        MockHttpServletRequest upload = uploadRequest();
        upload.addHeader("Authorization", "Bearer camera");
        MockFilterChain uploadChain = new MockFilterChain();
        filter.doFilter(upload, new MockHttpServletResponse(), uploadChain);
        assertNotNull(uploadChain.getRequest());

        MockHttpServletRequest get = uploadRequest();
        get.setMethod("GET");
        MockFilterChain getChain = new MockFilterChain();
        filter.doFilter(get, new MockHttpServletResponse(), getChain);
        assertNotNull(getChain.getRequest());
    }

    private static MockHttpServletRequest uploadRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI("/api/v1/camera/captures");
        request.setMethod("POST");
        return request;
    }

    private static FrameProperties properties(String apiToken, String cameraToken) {
        return new FrameProperties(apiToken, cameraToken, new FrameProperties.Camera(1024),
                0, 30, 0, 10, null,
                new FrameProperties.Inbox(true, "_Import", "Familie", 10),
                new FrameProperties.Selection(new FrameProperties.Recency(true, 30, 50)),
                null, new FrameProperties.QuietHours(false, "23:00", "06:00"),
                new FrameProperties.Processing(800, 480, 0.45, 1.35, 1, 1.15, 0.92),
                null, null, null);
    }
}
