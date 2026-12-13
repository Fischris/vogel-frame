package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.model.FrameState;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteFolder;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

final class FrameSelection {

    record Pick(RemoteImage image, String reason) {
    }

    record FolderCandidates(RemoteFolder folder, List<RemoteImage> images) {
    }

    record WeightedPick(RemoteImage image, String reason) {
    }

    private FrameSelection() {
    }

    static void synchronizeImages(FrameState state, Map<String, List<RemoteImage>> imagesByFolder, int maxQueueSize) {
        Map<String, Set<String>> knownByFolder = state.getKnownImages();
        Map<String, List<String>> queueByFolder = state.getNewImagesQueue();
        Map<String, List<String>> historyByFolder = state.getHistory();
        Set<String> activeFolders = new HashSet<>(imagesByFolder.keySet());

        knownByFolder.keySet().retainAll(activeFolders);
        queueByFolder.keySet().retainAll(activeFolders);
        historyByFolder.keySet().retainAll(activeFolders);

        for (Map.Entry<String, List<RemoteImage>> entry : imagesByFolder.entrySet()) {
            String folder = entry.getKey();
            List<RemoteImage> images = entry.getValue();
            Set<String> currentPaths = new LinkedHashSet<>();
            for (RemoteImage image : images) {
                currentPaths.add(image.href());
            }

            List<String> history = historyByFolder.get(folder);
            if (history != null) {
                Set<String> currentUids = images.stream().map(RemoteImage::uid).collect(java.util.stream.Collectors.toSet());
                history.retainAll(currentUids);
            }

            if (!knownByFolder.containsKey(folder)) {
                knownByFolder.put(folder, new HashSet<>(currentPaths));
                queueByFolder.remove(folder);
                continue;
            }

            Set<String> known = knownByFolder.get(folder);
            if (known == null) {
                known = new HashSet<>();
                knownByFolder.put(folder, known);
            }
            Set<String> knownPaths = known;
            List<String> newcomers = images.stream()
                    .filter(image -> !knownPaths.contains(image.href()))
                    .sorted(Comparator.comparing(RemoteImage::lastModified, Comparator.nullsFirst(Comparator.naturalOrder()))
                            .thenComparing(RemoteImage::name))
                    .map(RemoteImage::href)
                    .distinct()
                    .toList();

            List<String> queue = queueByFolder.computeIfAbsent(folder, ignored -> new ArrayList<>());
            LinkedHashSet<String> deduplicated = new LinkedHashSet<>(queue);
            deduplicated.retainAll(currentPaths);
            deduplicated.addAll(newcomers);
            queue.clear();
            queue.addAll(deduplicated);
            while (queue.size() > maxQueueSize) {
                queue.removeFirst();
            }
            known.retainAll(currentPaths);
            known.addAll(currentPaths);
        }
    }

    static Pick pickRegular(
            String folderName,
            List<RemoteImage> images,
            FrameState state,
            FrameProperties.Selection selection,
            Random random
    ) {
        List<String> queue = state.getNewImagesQueue().get(folderName);
        if (selection.newImagesFirst() && queue != null) {
            for (int i = 0; i < queue.size(); i++) {
                String path = queue.get(i);
                RemoteImage queuedImage = findByPath(images, path);
                if (queuedImage != null && !queuedImage.uid().equals(state.getLastUid())) {
                    queue.remove(path);
                    return new Pick(queuedImage, "rotation:new");
                }
            }
        }

        FrameProperties.Recency recency = selection.recency();
        if (recency.enabled() && images.size() > recency.recentPoolSize()) {
            List<RemoteImage> sorted = images.stream()
                    .sorted(Comparator.comparing(
                                    (RemoteImage image) -> image.lastModified() == null ? Instant.EPOCH : image.lastModified())
                            .reversed()
                            .thenComparing(RemoteImage::name, Comparator.reverseOrder()))
                    .toList();
            List<RemoteImage> recentPool = sorted.subList(0, recency.recentPoolSize());
            List<RemoteImage> olderPool = sorted.subList(recency.recentPoolSize(), sorted.size());
            boolean chooseRecent = random.nextInt(100) < recency.recentWeightPercent();
            List<RemoteImage> selectedPool = chooseRecent ? recentPool : olderPool;
            String reason = chooseRecent ? "rotation:recent" : "rotation:archive";
            return new Pick(pickFromPool(folderName, selectedPool, state, random), reason);
        }

        return new Pick(pickWholeFolder(folderName, images, state, random), "rotation");
    }

    static WeightedPick pickWeightedImage(
            List<FolderCandidates> folders,
            FrameState state,
            FrameProperties.Selection selection,
            Random random
    ) {
        int totalImages = folders.stream().mapToInt(folder -> folder.images().size()).sum();
        if (totalImages == 0) {
            return null;
        }

        String activeUid = state.getLastUid();
        List<FolderCandidates> eligible = totalImages == 1
                ? folders.stream().filter(folder -> !folder.images().isEmpty()).toList()
                : folders.stream()
                        .map(folder -> new FolderCandidates(
                                folder.folder(),
                                folder.images().stream()
                                        .filter(image -> !image.uid().equals(activeUid))
                                        .toList()))
                        .filter(folder -> !folder.images().isEmpty())
                        .toList();
        if (eligible.isEmpty()) {
            return null;
        }

        List<FolderCandidates> withUnseen = eligible.stream()
                .map(folder -> new FolderCandidates(
                        folder.folder(),
                        folder.images().stream()
                                .filter(image -> !state.getHistory()
                                        .getOrDefault(folder.folder().name(), List.of())
                                        .contains(image.uid()))
                                .toList()))
                .filter(folder -> !folder.images().isEmpty())
                .toList();
        boolean unseenExist = !withUnseen.isEmpty();
        List<FolderCandidates> weightedFolders = unseenExist ? withUnseen : eligible;
        FolderCandidates selectedFolder = pickWeightedFolder(weightedFolders, random);
        List<RemoteImage> candidates = selectedFolder.images();
        Pick picked = pickRegular(selectedFolder.folder().name(), candidates, state, selection, random);
        return new WeightedPick(picked.image(), picked.reason());
    }

    private static FolderCandidates pickWeightedFolder(List<FolderCandidates> folders, Random random) {
        int totalWeight = folders.stream().mapToInt(candidate -> candidate.folder().weight()).sum();
        int roll = random.nextInt(totalWeight);
        int cumulative = 0;
        for (FolderCandidates candidate : folders) {
            cumulative += candidate.folder().weight();
            if (roll < cumulative) {
                return candidate;
            }
        }
        return folders.getLast();
    }

    static void removeNewImageFromQueue(FrameState state, String folderName, String imagePath) {
        List<String> queue = state.getNewImagesQueue().get(folderName);
        if (queue != null) {
            queue.remove(imagePath);
        }
    }

    private static RemoteImage pickFromPool(
            String folderName,
            List<RemoteImage> pool,
            FrameState state,
            Random random
    ) {
        List<String> folderHistory = state.getHistory().computeIfAbsent(folderName, ignored -> new ArrayList<>());
        Set<String> poolUids = pool.stream().map(RemoteImage::uid).collect(java.util.stream.Collectors.toSet());
        List<RemoteImage> unseen = pool.stream().filter(image -> !folderHistory.contains(image.uid())).toList();
        if (unseen.isEmpty()) {
            folderHistory.removeIf(poolUids::contains);
            unseen = pool;
        }
        List<RemoteImage> alternatives = unseen.stream()
                .filter(image -> !image.uid().equals(state.getLastUid()))
                .toList();
        if (!alternatives.isEmpty()) {
            unseen = alternatives;
        }
        return unseen.get(random.nextInt(unseen.size()));
    }

    private static RemoteImage pickWholeFolder(
            String folderName,
            List<RemoteImage> images,
            FrameState state,
            Random random
    ) {
        List<String> history = state.getHistory().computeIfAbsent(folderName, ignored -> new ArrayList<>());
        List<RemoteImage> unseen = images.stream().filter(image -> !history.contains(image.uid())).toList();
        if (unseen.isEmpty()) {
            history.clear();
            unseen = images.stream().filter(image -> !image.uid().equals(state.getLastUid())).toList();
            if (unseen.isEmpty()) {
                unseen = images;
            }
        }
        return unseen.get(random.nextInt(unseen.size()));
    }

    private static RemoteImage findByPath(List<RemoteImage> images, String path) {
        return images.stream().filter(image -> image.href().equals(path)).findFirst().orElse(null);
    }
}
