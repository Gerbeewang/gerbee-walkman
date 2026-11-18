package com.yearring.music;

import static org.junit.Assert.*;

import org.junit.Test;

public class RandomPlaybackHistoryTest {
    @Test public void backAndForwardFollowTheActualSelectionOrder() {
        RandomPlaybackHistory history = new RandomPlaybackHistory(200);
        Song a = song("a"), b = song("b"), c = song("c");
        history.reset(a);
        history.record(b);
        history.record(c);
        assertSame(b, history.previous());
        history.record(b); // The service prepares the restored track again.
        assertSame(a, history.previous());
        history.record(a);
        assertNull(history.previous());
        assertSame(b, history.next());
        history.record(b);
        assertSame(c, history.next());
        assertNull(history.next());
    }

    @Test public void repeatedSongsAtDifferentPointsAreNotDeduplicated() {
        RandomPlaybackHistory history = new RandomPlaybackHistory(200);
        Song a = song("a"), b = song("b");
        history.record(a);
        history.record(b);
        history.record(a);
        assertSame(b, history.previous());
        assertSame(a, history.previous());
        assertSame(b, history.next());
        assertSame(a, history.next());
    }

    @Test public void retryingSameTrackRetainsTheForwardHistoryAndRefreshesMetadata() {
        RandomPlaybackHistory history = new RandomPlaybackHistory(200);
        Song a = song("a"), b = song("b"), refreshedA = song("a");
        history.reset(a);
        history.record(b);
        history.previous();
        history.record(refreshedA);
        assertSame(b, history.next());
        assertSame(refreshedA, history.previous());
    }

    @Test public void newSelectionAfterGoingBackReplacesOnlyTheForwardBranch() {
        RandomPlaybackHistory history = new RandomPlaybackHistory(200);
        Song a = song("a"), b = song("b"), c = song("c"), d = song("d");
        history.reset(a);
        history.record(b);
        history.record(c);
        history.previous();
        history.record(d);
        assertNull(history.next());
        assertSame(b, history.previous());
        assertSame(a, history.previous());
        assertSame(b, history.next());
        assertSame(d, history.next());
    }

    @Test public void capacityEvictsOldestEntriesWithoutBreakingNavigation() {
        RandomPlaybackHistory history = new RandomPlaybackHistory(3);
        history.record(song("old"));
        Song a = song("a"), b = song("b"), c = song("c");
        history.record(a);
        history.record(b);
        history.record(c);
        assertSame(b, history.previous());
        assertSame(a, history.previous());
        assertNull(history.previous());
        assertSame(b, history.next());
        assertSame(c, history.next());
    }

    @Test public void newSessionClearsPreviousSongsAndInvalidEntriesAreIgnored() {
        RandomPlaybackHistory history = new RandomPlaybackHistory(200);
        history.record(song("old"));
        Song seed = song("new");
        history.reset(seed);
        history.record(null);
        history.record(song(""));
        assertNull(history.previous());
        assertNull(history.next());
        history.reset(null);
        assertNull(history.previous());
        assertNull(history.next());
    }

    @Test public void changingStrategyCanDiscardFutureAndKeepThePast() {
        RandomPlaybackHistory history = new RandomPlaybackHistory(200);
        Song a = song("a"), b = song("b");
        history.record(a);
        history.record(b);
        history.record(song("old-future"));
        history.previous();
        history.discardForward();
        assertNull(history.next());
        assertSame(a, history.previous());
        assertSame(b, history.next());
    }

    private static Song song(String id) {
        return new Song(id, id, "artist", "album", "", "Folk", 2020, 180,
                false, "mp3", "audio/mpeg", "");
    }
}
