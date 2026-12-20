package dev.fischmann.vogelframe.repository;

import dev.fischmann.vogelframe.model.SpeedQueueEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SpeedQueueEntryRepository extends JpaRepository<SpeedQueueEntry, Long> {
    List<SpeedQueueEntry> findByStatusOrderByEnqueuedAtAscIdAsc(String status);
    Optional<SpeedQueueEntry> findFirstByStatusOrderByEnqueuedAtAscIdAsc(String status);
    Optional<SpeedQueueEntry> findBySourceKeyAndStatus(String sourceKey, String status);
    boolean existsBySourceKey(String sourceKey);
    long countByStatus(String status);
}
