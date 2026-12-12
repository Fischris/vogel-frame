package dev.fischmann.vogelframe.web;

import dev.fischmann.vogelframe.service.FrameManagerService;
import dev.fischmann.vogelframe.service.FrameManagerService.StatusSnapshot;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletResponse;
import java.security.SecureRandom;
import java.util.Base64;
import java.time.Instant;

@Controller
@RequestMapping("/preview")
public class PreviewController {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final FrameManagerService manager;
    private final TokenAuth auth;

    public PreviewController(FrameManagerService manager, TokenAuth auth) {
        this.manager = manager;
        this.auth = auth;
    }

    @GetMapping
    public String previewPage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(required = false) String token,
            Model model,
            HttpServletResponse response
    ) {
        auth.verify(authorization, token);
        byte[] nonceBytes = new byte[18];
        SECURE_RANDOM.nextBytes(nonceBytes);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader(
                "Content-Security-Policy",
                "default-src 'self'; img-src 'self'; script-src 'nonce-" + nonce
                        + "'; style-src 'nonce-" + nonce
                        + "'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'"
        );
        StatusSnapshot status = manager.getStatusSnapshot();
        model.addAttribute("meta", status.meta());
        model.addAttribute("etag", status.etag());
        model.addAttribute("lastSeen", status.clientLastSeen());
        model.addAttribute("synced", status.synced() ? "Ja" : "Ausstehend");
        model.addAttribute("token", token != null ? token : "");
        model.addAttribute("bust", Instant.now().getEpochSecond());
        model.addAttribute("cspNonce", nonce);
        return "preview";
    }

    @GetMapping("/image/{kind}")
    public ResponseEntity<byte[]> previewImage(
            @PathVariable String kind,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(required = false) String token
    ) {
        auth.verify(authorization, token);
        byte[] data = manager.getPreviewImage(kind);
        if (data == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Bild nicht gefunden");
        }
        MediaType type = "original".equals(kind) ? MediaType.IMAGE_JPEG : MediaType.IMAGE_PNG;
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(type)
                .body(data);
    }
}