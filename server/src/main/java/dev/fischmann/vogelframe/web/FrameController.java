package dev.fischmann.vogelframe.web;

import dev.fischmann.vogelframe.service.FrameManagerService;
import dev.fischmann.vogelframe.service.FrameManagerService.FramePayload;
import dev.fischmann.vogelframe.service.FrameManagerService.StatusSnapshot;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class FrameController {

    private final FrameManagerService manager;
    private final TokenAuth auth;

    public FrameController(FrameManagerService manager, TokenAuth auth) {
        this.manager = manager;
        this.auth = auth;
    }

    @GetMapping("/frame")
    public ResponseEntity<byte[]> getFrame(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch
    ) {
        auth.verify(authorization, null);
        FramePayload payload = manager.getCurrentFrameForClient(ifNoneMatch);
        if (payload == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Noch kein Frame verfügbar");
        }

        if (ifNoneMatch != null && ifNoneMatch.trim().equals(payload.etag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .cacheControl(CacheControl.noStore())
                    .eTag(payload.etag())
                    .build();
        }

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .eTag(payload.etag())
                .contentType(MediaType.IMAGE_PNG)
                .body(payload.devicePng());
    }

    @PostMapping("/next")
    public Map<String, Object> triggerNext(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(required = false) String token
    ) throws IOException, InterruptedException {
        auth.verify(authorization, token);
        boolean changed = manager.runCycle(true);
        StatusSnapshot status = manager.getStatusSnapshot();
        return Map.of(
                "changed", changed,
                "etag", status.etag(),
                "meta", status.meta() != null ? status.meta() : Map.of()
        );
    }
}