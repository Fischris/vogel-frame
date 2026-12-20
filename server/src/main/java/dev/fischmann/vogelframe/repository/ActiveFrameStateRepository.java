package dev.fischmann.vogelframe.repository;

import dev.fischmann.vogelframe.model.ActiveFrameState;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ActiveFrameStateRepository extends JpaRepository<ActiveFrameState, Integer> {
}
