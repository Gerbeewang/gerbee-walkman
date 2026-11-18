package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.media.MediaDescription;
import android.media.session.MediaSession;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35})
public class MediaQueueProjectionTest {
    private final MediaQueueProjection projection = new MediaQueueProjection();

    @Test
    public void largeQueuePublishesBoundedWindowWithCurrentTrackAndGlobalPosition() {
        List<Song> songs = songs(5000);
        MediaQueueProjection.Snapshot snapshot = projection.update(songs, 1, 2500, songs.get(2500), true);

        assertEquals(101, snapshot.items.size());
        assertEquals(2501, snapshot.trackNumber);
        assertEquals(5000, snapshot.totalTracks);
        assertEquals("song-2500", snapshot.mediaId);
        assertEquals(2500, snapshot.indexForId(snapshot.activeId));
        assertEquals("song-2450", snapshot.items.get(0).getDescription().getMediaId());
        assertEquals("song-2550", snapshot.items.get(100).getDescription().getMediaId());
        assertActiveMatches(snapshot, songs.get(2500));
    }

    @Test
    public void windowsAtBothEndsAreFilledAndSmallQueuesRemainComplete() {
        List<Song> songs = songs(200);
        MediaQueueProjection.Snapshot start = projection.update(songs, 1, 0, songs.get(0), true);
        MediaQueueProjection.Snapshot end = projection.update(songs, 1, 199, songs.get(199), true);
        assertEquals(101, start.items.size());
        assertEquals("song-100", start.items.get(100).getDescription().getMediaId());
        assertEquals(101, end.items.size());
        assertEquals("song-99", end.items.get(0).getDescription().getMediaId());
        assertEquals(199, end.indexForId(end.activeId));

        List<Song> small = songs(3);
        MediaQueueProjection.Snapshot all = projection.update(small, 2, 1, small.get(1), true);
        assertEquals(3, all.items.size());
        assertEquals(1, all.indexForId(all.activeId));
    }

    @Test
    public void queueIdsRemainStableAcrossWindowMovementAndReturningToEarlierTrack() {
        List<Song> songs = songs(500);
        MediaQueueProjection.Snapshot first = projection.update(songs, 7, 100, songs.get(100), true);
        MediaQueueProjection.Snapshot neighbor = projection.update(songs, 7, 110, songs.get(110), true);
        assertEquals(100, neighbor.indexForId(first.activeId));
        assertEquals(first.items.get(60).getQueueId(), neighbor.activeId);

        MediaQueueProjection.Snapshot distant = projection.update(songs, 7, 400, songs.get(400), true);
        assertEquals(-1, distant.indexForId(first.activeId));
        MediaQueueProjection.Snapshot returned = projection.update(songs, 7, 100, songs.get(100), true);
        assertEquals(first.activeId, returned.activeId);
    }

    @Test
    public void replacingSameSizedQueueInvalidatesEveryOldId() {
        List<Song> songs = songs(150);
        MediaQueueProjection.Snapshot old = projection.update(songs, 17, 50, songs.get(50), true);
        MediaQueueProjection.Snapshot replacement = projection.update(songs, 18, 50, songs.get(50), true);
        for (MediaSession.QueueItem item : old.items) {
            assertEquals(-1, replacement.indexForId(item.getQueueId()));
        }
        assertNotEquals(old.activeId, replacement.activeId);

        // Even reusing a revision number cannot resurrect IDs from an older generation.
        MediaQueueProjection.Snapshot revisited = projection.update(songs, 17, 50, songs.get(50), true);
        assertNotEquals(old.activeId, revisited.activeId);
    }

    @Test
    public void randomTrackHasResolvableActiveItemWithoutMappingToSequenceIndex() {
        List<Song> songs = songs(4);
        MediaQueueProjection.Snapshot random = projection.update(songs, 1, 2, songs.get(2), false);
        assertEquals(1, random.items.size());
        assertEquals(1, random.trackNumber);
        assertEquals(1, random.totalTracks);
        assertEquals(-1, random.indexForId(random.activeId));
        assertActiveMatches(random, songs.get(2));

        Song sameTrackCopy = songs.get(2).withStarred(true);
        MediaQueueProjection.Snapshot same = projection.update(songs, 1, 2, sameTrackCopy, false);
        assertEquals(random.activeId, same.activeId);
        MediaQueueProjection.Snapshot next = projection.update(songs, 1, 2, songs.get(3), false);
        assertNotEquals(random.activeId, next.activeId);
        MediaQueueProjection.Snapshot again = projection.update(songs, 1, 2, songs.get(2), false);
        assertNotEquals(random.activeId, again.activeId);
    }

    @Test
    public void randomRevisionChangeAlsoInvalidatesItsOldActiveId() {
        Song song = song("radio");
        MediaQueueProjection.Snapshot first = projection.update(Collections.emptyList(), 1, -1, song, false);
        MediaQueueProjection.Snapshot second = projection.update(Collections.emptyList(), 2, -1, song, false);
        assertNotEquals(first.activeId, second.activeId);
    }

    @Test
    public void invalidOrMismatchedSequentialIndexFallsBackToCurrentTrackOnly() {
        List<Song> songs = songs(3);
        for (int index : new int[] {-1, 0, 3}) {
            MediaQueueProjection.Snapshot result = projection.update(songs, 1, index, songs.get(2), true);
            assertEquals(1, result.items.size());
            assertEquals(-1, result.indexForId(result.activeId));
            assertActiveMatches(result, songs.get(2));
        }
    }

    @Test
    public void matchingSongIdAllowsCurrentTrackCopyAndDuplicateIdsKeepDistinctQueueIds() {
        Song song = song("same");
        List<Song> songs = Arrays.asList(song, song.withStarred(true));
        MediaQueueProjection.Snapshot result = projection.update(songs, 1, 1, song.withStarred(false), true);
        assertEquals(2, result.items.size());
        assertNotEquals(result.items.get(0).getQueueId(), result.items.get(1).getQueueId());
        assertEquals(1, result.indexForId(result.activeId));
    }

    @Test
    public void currentNullProducesEmptyQueueAndNoActiveId() {
        List<Song> songs = songs(3);
        projection.update(songs, 1, 0, songs.get(0), true);
        MediaQueueProjection.Snapshot empty = projection.update(songs, 1, 0, null, true);
        assertTrue(empty.items.isEmpty());
        assertEquals(MediaSession.QueueItem.UNKNOWN_ID, empty.activeId);
        assertEquals(0, empty.trackNumber);
        assertEquals(0, empty.totalTracks);
        assertEquals("", empty.mediaId);
        assertEquals(-1, empty.indexForId(1));
    }

    @Test
    public void descriptionsPreserveSongFieldsAndMissingSongIdGetsNonemptyStableId() {
        Song song = song("");
        MediaQueueProjection.Snapshot result = projection.update(null, 1, -1, song, false);
        MediaDescription description = result.items.get(0).getDescription();
        assertFalse(description.getMediaId().isEmpty());
        assertEquals(result.mediaId, description.getMediaId());
        assertEquals(song.title, description.getTitle().toString());
        assertEquals(song.artist, description.getSubtitle().toString());
        assertEquals(song.album, description.getDescription().toString());
        assertEquals(result.activeId, projection.update(null, 1, -1, song, false).activeId);
    }

    @Test
    public void unknownAndUnpublishedIdsCannotSelectSongs() {
        List<Song> songs = songs(200);
        MediaQueueProjection.Snapshot result = projection.update(songs, 1, 100, songs.get(100), true);
        for (long id : new long[] {MediaSession.QueueItem.UNKNOWN_ID, 0, Long.MIN_VALUE, Long.MAX_VALUE}) {
            assertEquals(-1, result.indexForId(id));
        }
        Set<Long> ids = new HashSet<>();
        for (MediaSession.QueueItem item : result.items) {
            assertTrue(ids.add(item.getQueueId()));
            int index = result.indexForId(item.getQueueId());
            assertEquals(songs.get(index).id, item.getDescription().getMediaId());
        }
    }

    @Test
    public void unchangedInputsReuseSnapshotAndPublishedItemsAreImmutable() {
        List<Song> songs = songs(3);
        MediaQueueProjection.Snapshot result = projection.update(songs, 1, 1, songs.get(1), true);
        assertSame(result, projection.update(songs, 1, 1, songs.get(1), true));
        try {
            result.items.clear();
            throw new AssertionError("Published queue must be immutable");
        } catch (UnsupportedOperationException expected) {
            assertEquals(3, result.items.size());
        }
    }

    private static void assertActiveMatches(MediaQueueProjection.Snapshot snapshot, Song expected) {
        int matches = 0;
        for (MediaSession.QueueItem item : snapshot.items) {
            if (item.getQueueId() == snapshot.activeId) {
                assertEquals(expected.title, item.getDescription().getTitle().toString());
                assertEquals(snapshot.mediaId, item.getDescription().getMediaId());
                matches++;
            }
        }
        assertEquals("Active ID must identify exactly one published item", 1, matches);
    }

    private static List<Song> songs(int count) {
        List<Song> songs = new ArrayList<>();
        for (int i = 0; i < count; i++) songs.add(song("song-" + i));
        return songs;
    }

    private static Song song(String id) {
        return new Song(id, "Title " + id, "Artist", "Album", "", "", 2026,
                120, false, "mp3", "audio/mpeg", "");
    }
}
