package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.model.BirdCapture;
import dev.fischmann.vogelframe.model.BirdCaptureMedia;
import dev.fischmann.vogelframe.repository.BirdCaptureMediaRepository;
import dev.fischmann.vogelframe.repository.BirdCaptureRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class BirdCaptureService {
    private final BirdCaptureRepository captures;
    private final BirdCaptureMediaRepository captureMedia;

    public BirdCaptureService(BirdCaptureRepository captures, BirdCaptureMediaRepository captureMedia) {
        this.captures = captures;
        this.captureMedia = captureMedia;
    }

    @Transactional
    public void save(BirdCapture capture, byte[] rawImage) {
        captures.save(capture);
        captureMedia.save(new BirdCaptureMedia(capture.getId(), rawImage));
    }

    @Transactional(readOnly = true)
    public List<BirdCapture> latest(int limit) {
        return captures.findTop100ByOrderByCapturedAtDesc().stream().limit(limit).toList();
    }

    @Transactional(readOnly = true)
    public Optional<byte[]> image(UUID id) {
        return captureMedia.findById(id).map(BirdCaptureMedia::getRawImage);
    }
}
