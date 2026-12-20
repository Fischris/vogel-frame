package dev.fischmann.vogelframe.web;

import dev.fischmann.vogelframe.config.FrameProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
public class TokenAuth {

    private final byte[] expectedToken;
    private final byte[] expectedCameraToken;

    public TokenAuth(FrameProperties props) {
        String apiToken = props.apiToken();
        this.expectedToken = apiToken == null || apiToken.isBlank()
                ? new byte[0]
                : apiToken.getBytes(StandardCharsets.UTF_8);
        String cameraToken = props.cameraApiToken();
        this.expectedCameraToken = cameraToken == null ? new byte[0] : cameraToken.getBytes(StandardCharsets.UTF_8);
    }

    public void verify(String authorizationHeader, String queryToken) {
        String candidate = bearerCandidate(authorizationHeader);
        if (candidate == null && queryToken != null && !queryToken.isBlank()) {
            candidate = queryToken.trim();
        }
        verifyCandidate(candidate);
    }

    public void verifyBearer(String authorizationHeader) {
        verifyCandidate(bearerCandidate(authorizationHeader));
    }

    public void verifyCameraBearer(String authorizationHeader) {
        if (!isCameraBearerValid(authorizationHeader)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized");
        }
    }

    public boolean hasCameraToken() {
        return expectedCameraToken.length > 0;
    }

    public boolean isCameraBearerValid(String authorizationHeader) {
        String candidate = bearerCandidate(authorizationHeader);
        return candidate != null && hasCameraToken() && MessageDigest.isEqual(
                candidate.getBytes(StandardCharsets.UTF_8), expectedCameraToken);
    }

    private static String bearerCandidate(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            return null;
        }
        return authorizationHeader.substring(7).trim();
    }

    private void verifyCandidate(String candidate) {
        if (candidate == null || expectedToken.length == 0 || !MessageDigest.isEqual(
                candidate.getBytes(StandardCharsets.UTF_8), expectedToken)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized");
        }
    }
}