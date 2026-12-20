package dev.fischmann.vogelframe.web;

import dev.fischmann.vogelframe.config.FrameProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CameraUploadAuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private FrameProperties properties;

    @Test
    void rejectsUnauthorizedMultipartBeforeParsingAndKeepsGetOnApiToken() throws Exception {
        mockMvc.perform(post("/api/v1/camera/captures")
                        .header("Authorization", "Bearer " + properties.apiToken())
                        .contentType(MediaType.parseMediaType("multipart/form-data; boundary=broken"))
                        .content("not-a-valid-multipart-body"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/camera/captures")
                        .header("Authorization", "Bearer " + properties.cameraApiToken()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/camera/captures")
                        .header("Authorization", "Bearer " + properties.apiToken()))
                .andExpect(status().isOk());
    }
}
