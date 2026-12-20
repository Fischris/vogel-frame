package dev.fischmann.vogelframe.repository;

import dev.fischmann.vogelframe.model.BirdCapture;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface BirdCaptureRepository extends JpaRepository<BirdCapture, UUID> {
    List<BirdCapture> findTop100ByOrderByCapturedAtDesc();
    long countByAnalysisStatus(String analysisStatus);
}
