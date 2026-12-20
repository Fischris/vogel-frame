package dev.fischmann.vogelframe.repository;

import dev.fischmann.vogelframe.model.BirdCaptureMedia;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface BirdCaptureMediaRepository extends JpaRepository<BirdCaptureMedia, UUID> {
}
