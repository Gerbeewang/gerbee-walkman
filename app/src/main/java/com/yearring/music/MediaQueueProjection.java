package com.yearring.music;

import android.media.MediaDescription;
import android.media.session.MediaSession;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A bounded, coherent now-playing queue for system and Bluetooth controllers. */
final class MediaQueueProjection {
    private static final int MAX_ITEMS = 101;

    private long nextId = 1;
    private boolean hasRevision;
    private long queueRevision;
    private int sequenceSize;
    private long sequenceBaseId;
    private Song singleSong;
    private long singleId = MediaSession.QueueItem.UNKNOWN_ID;

    private List<Song> cachedSequence;
    private long cachedRevision;
    private int cachedIndex;
    private Song cachedCurrent;
    private boolean cachedSequential;
    private Snapshot cached;

    Snapshot update(List<Song> sequence, long revision, int currentIndex,
                    Song current, boolean sequential) {
        int size = sequence == null ? 0 : sequence.size();
        if (cached != null && cachedSequence == sequence && cachedRevision == revision
                && cachedIndex == currentIndex && cachedCurrent == current
                && cachedSequential == sequential && sequenceSize == size) {
            return cached;
        }

        // A new list generation owns a fresh ID range. A delayed command from the car
        // must never reinterpret an old queue ID as an index in a replacement list.
        if (!hasRevision || queueRevision != revision || sequenceSize != size) {
            hasRevision = true;
            queueRevision = revision;
            sequenceSize = size;
            sequenceBaseId = nextId;
            nextId += size;
            singleSong = null;
            singleId = MediaSession.QueueItem.UNKNOWN_ID;
        }

        Snapshot result;
        if (current == null) {
            singleSong = null;
            singleId = MediaSession.QueueItem.UNKNOWN_ID;
            result = new Snapshot(Collections.emptyList(),
                    MediaSession.QueueItem.UNKNOWN_ID, 0, 0, "", -1);
        } else if (sequential && currentIndex >= 0 && currentIndex < size
                && sameSong(sequence.get(currentIndex), current)) {
            int count = Math.min(MAX_ITEMS, size);
            int first = Math.max(0, Math.min(currentIndex - count / 2, size - count));
            List<MediaSession.QueueItem> items = new ArrayList<>(count);
            for (int index = first; index < first + count; index++) {
                Song song = sequence.get(index);
                items.add(item(song, sequenceBaseId + index));
            }
            long activeId = sequenceBaseId + currentIndex;
            result = new Snapshot(items, activeId, currentIndex + 1, size,
                    mediaId(current, activeId), first);
            singleSong = null;
            singleId = MediaSession.QueueItem.UNKNOWN_ID;
        } else {
            if (singleId == MediaSession.QueueItem.UNKNOWN_ID || !sameSong(singleSong, current)) {
                singleId = nextId++;
            }
            singleSong = current;
            result = new Snapshot(Collections.singletonList(item(current, singleId)),
                    singleId, 1, 1, mediaId(current, singleId), -1);
        }

        cachedSequence = sequence;
        cachedRevision = revision;
        cachedIndex = currentIndex;
        cachedCurrent = current;
        cachedSequential = sequential;
        cached = result;
        return result;
    }

    private static boolean sameSong(Song first, Song second) {
        return first == second || (first != null && second != null
                && first.id != null && !Compat.isBlank(first.id) && first.id.equals(second.id));
    }

    private static MediaSession.QueueItem item(Song song, long queueId) {
        MediaDescription description = new MediaDescription.Builder()
                .setMediaId(mediaId(song, queueId))
                .setTitle(song == null || song.title == null ? "" : song.title)
                .setSubtitle(song == null || song.artist == null ? "" : song.artist)
                .setDescription(song == null || song.album == null ? "" : song.album)
                .build();
        return new MediaSession.QueueItem(description, queueId);
    }

    private static String mediaId(Song song, long queueId) {
        return song != null && song.id != null && !Compat.isBlank(song.id)
                ? song.id : "gerbee:queue:" + queueId;
    }

    static final class Snapshot {
        final List<MediaSession.QueueItem> items;
        final long activeId;
        final int trackNumber;
        final int totalTracks;
        final String mediaId;
        private final int firstSequenceIndex;

        private Snapshot(List<MediaSession.QueueItem> items, long activeId,
                         int trackNumber, int totalTracks, String mediaId,
                         int firstSequenceIndex) {
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
            this.activeId = activeId;
            this.trackNumber = trackNumber;
            this.totalTracks = totalTracks;
            this.mediaId = mediaId;
            this.firstSequenceIndex = firstSequenceIndex;
        }

        /** Only IDs actually published in this sequential snapshot can select a track. */
        int indexForId(long id) {
            if (firstSequenceIndex < 0 || items.isEmpty()
                    || id == MediaSession.QueueItem.UNKNOWN_ID) return -1;
            long offset = id - items.get(0).getQueueId();
            if (offset < 0 || offset >= items.size()) return -1;
            return firstSequenceIndex + (int) offset;
        }
    }
}
