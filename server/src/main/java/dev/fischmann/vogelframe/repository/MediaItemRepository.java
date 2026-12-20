package dev.fischmann.vogelframe.repository;

import dev.fischmann.vogelframe.model.MediaItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MediaItemRepository extends JpaRepository<MediaItem, Long> {
    Optional<MediaItem> findBySourceKey(String sourceKey);
    boolean existsBySourceKey(String sourceKey);
    List<MediaItem> findBySourceKeyIn(Iterable<String> sourceKeys);
    List<MediaItem> findByFolderNameAndActiveInSourceTrue(String folderName);
}
