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

    public TokenAuth(FrameProperties props) {
        String apiToken = props.apiToken();
        if (apiToken == null || apiToken.isBlank()) {
            throw new IllegalStateException("API_TOKEN muss gesetzt und darf nicht leer sein.");
        }
        this.expectedToken = apiToken.getBytes(StandardCharsets.UTF_8);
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

    private static String bearerCandidate(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            return null;
        }
        return authorizationHeader.substring(7).trim();
    }

    private void verifyCandidate(String candidate) {
        if (candidate == null || !MessageDigest.isEqual(
                candidate.getBytes(StandardCharsets.UTF_8), expectedToken)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized");
        }
    }
}