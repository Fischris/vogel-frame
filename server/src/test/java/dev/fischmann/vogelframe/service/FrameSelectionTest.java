package dev.fischmann.vogelframe.service;

import dev.fischmann.vogelframe.config.FrameProperties;
import dev.fischmann.vogelframe.model.FrameState;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteFolder;
import dev.fischmann.vogelframe.webdav.NextcloudWebDavClient.RemoteImage;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameSelectionTest {

    @Test
    void firstSyncSetsBaselineWithoutQueueingExistingImages() {
        FrameState state = new FrameState();
        List<RemoteImage> existing = List.of(image("a.jpg", 1), image("b.jpg", 2));

        FrameSelection.synchronizeImages(state, Map.of("30_Familie", existing), 200);

        assertEquals(Set.of("/30_Familie/a.jpg", "/30_Familie/b.jpg"),
                state.getKnownImages().get("30_Familie"));
        assertFalse(state.getNewImagesQueue().containsKey("30_Familie"));
    }

    @Test
    void newcomerQueueIsFifoDeduplicatedAndPrunesRemovedImages() {
        FrameState state = new FrameState();
        state.getKnownImages().put("30_Familie", new HashSet<>(Set.of("/30_Familie/old.jpg")));
        state.getHistory().put("30_Familie", new ArrayList<>(List.of("old::1", "gone::1")));
        RemoteImage old = image("old.jpg", 1);
        RemoteImage firstNew = image("new-a.jpg", 10);
        RemoteImage duplicatePath = new RemoteImage(
                "new-a.jpg", "/30_Familie/new-a.jpg", "new-version", Instant.ofEpochSecond(11), "30_Familie");
        RemoteImage secondNew = image("new-b.jpg", 20);

        FrameSelection.synchronizeImages(state,
                Map.of("30_Familie", List.of(old, secondNew, firstNew, duplicatePath)), 10);
        assertEquals(List.of("/30_Familie/new-a.jpg", "/30_Familie/new-b.jpg"),
                state.getNewImagesQueue().get("30_Familie"));

        FrameSelection.Pick picked = FrameSelection.pickRegular(
                "30_Familie", List.of(old, firstNew, secondNew), state, selection(30, 50), new Random(1));
        assertEquals(firstNew.href(), picked.image().href());
        assertEquals("rotation:new", picked.reason());
        assertEquals(List.of("/30_Familie/new-b.jpg"), state.getNewImagesQueue().get("30_Familie"));

        FrameSelection.synchronizeImages(state, Map.of("30_Familie", List.of(old, secondNew)), 10);
        assertEquals(List.of("/30_Familie/new-b.jpg"), state.getNewImagesQueue().get("30_Familie"));
        assertFalse(state.getHistory().get("30_Familie").contains("gone::1"));
        assertFalse(state.getKnownImages().get("30_Familie").contains(firstNew.href()));
    }

    @Test
    void queueSkipsCurrentImageUntilNextRegularSelection() {
        FrameState state = new FrameState();
        RemoteImage current = image("current.jpg", 1);
        RemoteImage next = image("next.jpg", 2);
        state.setLastUid(current.uid());
        state.getNewImagesQueue().put("30_Familie",
                new ArrayList<>(List.of(current.href(), next.href())));

        FrameSelection.Pick picked = FrameSelection.pickRegular(
                "30_Familie", List.of(current, next), state, selection(30, 50), new Random(1));

        assertEquals(next.uid(), picked.image().uid());
        assertEquals(List.of(current.href()), state.getNewImagesQueue().get("30_Familie"));
    }

    @Test
    void prioritySelectedImageIsRemovedFromNewcomerQueue() {
        FrameState state = new FrameState();
        state.getNewImagesQueue().put("60_Voegel", new ArrayList<>(List.of("/60_Voegel/new.jpg")));

        FrameSelection.removeNewImageFromQueue(state, "60_Voegel", "/60_Voegel/new.jpg");

        assertTrue(state.getNewImagesQueue().get("60_Voegel").isEmpty());
    }

    @Test
    void queueDropsOldestEntriesWhenItExceedsItsConfiguredBound() {
        FrameState state = new FrameState();
        state.getKnownImages().put("30_Familie", new HashSet<>(Set.of("/30_Familie/old.jpg")));
        List<RemoteImage> newcomers = List.of(
                image("old.jpg", 1), image("new-a.jpg", 10), image("new-b.jpg", 20), image("new-c.jpg", 30));

        FrameSelection.synchronizeImages(state, Map.of("30_Familie", newcomers), 2);

        assertEquals(List.of("/30_Familie/new-b.jpg", "/30_Familie/new-c.jpg"),
                state.getNewImagesQueue().get("30_Familie"));
    }

    @Test
    void pruningRemovesFoldersThatAreNoLongerScanned() {
        FrameState state = new FrameState();
        state.getKnownImages().put("60_Voegel", new HashSet<>(Set.of("/60_Voegel/bird.jpg")));
        state.getNewImagesQueue().put("60_Voegel", new ArrayList<>(List.of("/60_Voegel/bird.jpg")));
        state.getHistory().put("60_Voegel", new ArrayList<>(List.of("bird::etag")));

        FrameSelection.synchronizeImages(state, Map.of("30_Familie", List.of(image("family.jpg", 1))), 200);

        assertFalse(state.getKnownImages().containsKey("60_Voegel"));
        assertFalse(state.getNewImagesQueue().containsKey("60_Voegel"));
        assertFalse(state.getHistory().containsKey("60_Voegel"));
    }

    @Test
    void recencySplitUsesFilenameDescendingAndResetsOnlySelectedPoolHistory() {
        FrameState state = new FrameState();
        RemoteImage recentZ = image("z.jpg", 30);
        RemoteImage recentA = image("a.jpg", 30);
        RemoteImage archive = image("archive.jpg", 1);
        state.getHistory().put("30_Familie", new ArrayList<>(
                List.of(recentZ.uid(), recentA.uid(), archive.uid(), "unrelated::etag")));

        FrameSelection.Pick picked = FrameSelection.pickRegular(
                "30_Familie", List.of(recentA, archive, recentZ), state, selection(1, 100), new Random(0));

        assertEquals(recentZ.uid(), picked.image().uid());
        assertEquals("rotation:recent", picked.reason());
        assertEquals(List.of(recentA.uid(), archive.uid(), "unrelated::etag"),
                state.getHistory().get("30_Familie"));
    }

    @Test
    void smallFoldersKeepWholeFolderShuffleBagFallback() {
        FrameState state = new FrameState();
        FrameSelection.Pick picked = FrameSelection.pickRegular(
                "30_Familie", List.of(image("a.jpg", 1), image("b.jpg", 2)),
                state, selection(30, 50), new Random(0));

        assertEquals("rotation", picked.reason());
        assertNotNull(picked.image());
    }

    @Test
    void oldStateJsonLoadsWithEmptySelectionMaps() throws Exception {
        FrameState oldState = JsonMapper.builder().build().readValue(
                "{\"lastRefreshEpochSec\":12,\"history\":{\"30_Familie\":[\"a\"]}}",
                FrameState.class);

        assertNotNull(oldState.getKnownImages());
        assertNotNull(oldState.getNewImagesQueue());
        assertTrue(oldState.getKnownImages().isEmpty());
        assertTrue(oldState.getNewImagesQueue().isEmpty());
        assertEquals(oldState.getKnownImages(), oldState.copy().getKnownImages());
    }

    @Test
    void validatesSelectionLimits() {
        assertThrows(IllegalArgumentException.class,
                () -> new FrameProperties.Selection(true, 0, selection(30, 50).recency()));
        assertThrows(IllegalArgumentException.class,
                () -> new FrameProperties.Recency(true, 0, 50));
        assertThrows(IllegalArgumentException.class,
                () -> new FrameProperties.Recency(true, 30, 101));
    }

    @Test
    void excludesActiveHighWeightSingleImageFolderBeforeWeightedSelection() {
        FrameState state = new FrameState();
        RemoteImage activePrio = image("prio.jpg", 1, "45_Prio");
        RemoteImage familyA = image("family-a.jpg", 2, "25_Familie");
        RemoteImage familyB = image("family-b.jpg", 3, "25_Familie");
        state.setLastUid(activePrio.uid());

        FrameSelection.WeightedPick picked = weightedPick(state,
                folder("45_Prio", 45, activePrio),
                folder("25_Familie", 25, familyA, familyB));

        assertTrue(picked.image().folderName().equals("25_Familie"));
        assertFalse(picked.image().uid().equals(activePrio.uid()));
    }

    @Test
    void unseenFamilyImageIsPreferredOverPreviouslyShownPrioImage() {
        FrameState state = new FrameState();
        RemoteImage activeFamily = image("family-a.jpg", 1, "25_Familie");
        RemoteImage unseenFamily = image("family-b.jpg", 2, "25_Familie");
        RemoteImage shownPrio = image("prio.jpg", 3, "45_Prio");
        state.setLastUid(activeFamily.uid());
        state.getHistory().put("25_Familie", new ArrayList<>(List.of(activeFamily.uid())));
        state.getHistory().put("45_Prio", new ArrayList<>(List.of(shownPrio.uid())));

        FrameSelection.WeightedPick picked = weightedPick(state,
                folder("45_Prio", 45, shownPrio),
                folder("25_Familie", 25, activeFamily, unseenFamily));

        assertEquals(unseenFamily.uid(), picked.image().uid());
    }

    @Test
    void singleImageFoldersAlternateWhenAllImagesWereAlreadyShown() {
        FrameState state = new FrameState();
        RemoteImage prio = image("prio.jpg", 1, "45_Prio");
        RemoteImage family = image("family.jpg", 2, "25_Familie");
        state.getHistory().put("45_Prio", new ArrayList<>(List.of(prio.uid())));
        state.getHistory().put("25_Familie", new ArrayList<>(List.of(family.uid())));

        state.setLastUid(prio.uid());
        FrameSelection.WeightedPick first = weightedPick(state,
                folder("45_Prio", 45, prio), folder("25_Familie", 25, family));
        assertEquals(family.uid(), first.image().uid());

        state.setLastUid(family.uid());
        FrameSelection.WeightedPick second = weightedPick(state,
                folder("45_Prio", 45, prio), folder("25_Familie", 25, family));
        assertEquals(prio.uid(), second.image().uid());
    }

    @Test
    void allowsOnlyImageToBeSelectedAgainForExistingSkipBehavior() {
        FrameState state = new FrameState();
        RemoteImage onlyImage = image("only.jpg", 1, "45_Prio");
        state.setLastUid(onlyImage.uid());

        FrameSelection.WeightedPick picked = weightedPick(state, folder("45_Prio", 45, onlyImage));

        assertEquals(onlyImage.uid(), picked.image().uid());
    }

    private static FrameSelection.WeightedPick weightedPick(FrameState state, FrameSelection.FolderCandidates... folders) {
        return FrameSelection.pickWeightedImage(List.of(folders), state, selection(30, 50), new Random(0));
    }

    private static FrameSelection.FolderCandidates folder(String name, int weight, RemoteImage... images) {
        return new FrameSelection.FolderCandidates(new RemoteFolder(name, "/" + name + "/", weight), List.of(images));
    }

    private static FrameProperties.Selection selection(int poolSize, int recentWeight) {
        return new FrameProperties.Selection(true, 200,
                new FrameProperties.Recency(true, poolSize, recentWeight));
    }

    private static RemoteImage image(String filename, long timestamp) {
        return image(filename, timestamp, "30_Familie");
    }

    private static RemoteImage image(String filename, long timestamp, String folder) {
        String path = "/" + folder + "/" + filename;
        return new RemoteImage(filename, path, "etag-" + timestamp, Instant.ofEpochSecond(timestamp), folder);
    }
}
