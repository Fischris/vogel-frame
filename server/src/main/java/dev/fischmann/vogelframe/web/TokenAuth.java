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
        this.expectedToken = props.apiToken().getBytes(StandardCharsets.UTF_8);
    }

    public void verify(String authorizationHeader, String queryToken) {
        String candidate = null;
        if (authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            candidate = authorizationHeader.substring(7).trim();
        } else if (queryToken != null && !queryToken.isBlank()) {
            candidate = queryToken.trim();
        }

        if (candidate == null
                || !MessageDigest.isEqual(candidate.getBytes(StandardCharsets.UTF_8), expectedToken)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized");
        }
    }
}