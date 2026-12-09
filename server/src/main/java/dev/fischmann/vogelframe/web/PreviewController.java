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

import java.time.Instant;

@Controller
@RequestMapping("/preview")
public class PreviewController {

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
            Model model
    ) {
        auth.verify(authorization, token);
        StatusSnapshot status = manager.getStatusSnapshot();
        model.addAttribute("meta", status.meta());
        model.addAttribute("etag", status.etag());
        model.addAttribute("lastSeen", status.clientLastSeen());
        model.addAttribute("synced", status.synced() ? "Ja" : "Ausstehend");
        model.addAttribute("token", token != null ? token : "");
        model.addAttribute("bust", Instant.now().getEpochSecond());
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