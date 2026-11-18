package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.Test;

/** Behavioral checks for strict, metadata-based radio selection. No server is needed. */
public class GenreRadioSelectorTest {
    @Test public void blankUnknownAndLanguageOnlyTagsDoNotEnableStyleRadio() {
        assertFalse(GenreRadioSelector.hasGenre(null));
        for (String tag : Arrays.asList(null, "", " \t ", "Unknown", "N/A", "Other", "未知",
                "国语", "粤语", "中文", "English", "欧美", "日语")) {
            assertFalse("Not a usable style: " + tag, GenreRadioSelector.hasGenre(song("seed", tag)));
        }
    }

    @Test public void languageAndUnknownTagsAreIgnoredInsideMultiValueFields() {
        assertEquals(Set.of("folk"), GenreRadioSelector.tags(song("seed", "国语; Folk | Unknown")));
        assertEquals(Set.of("pop"), GenreRadioSelector.tags(song("seed", "N/A;Pop")));
    }

    @Test public void aliasesCaseSpacingAndSeparatorsResolveTheSameStyles() {
        Song seed = song("seed", "  FOLK ; 民谣，Hip-Hop|说唱 / 爵士  ");
        assertEquals(Set.of("folk", "hip hop", "jazz"), GenreRadioSelector.tags(seed));
        assertEquals(Set.of("indie rock"), GenreRadioSelector.tags(song("indie", "Indie_Rock; 独立摇滚")));
    }

    @Test public void rAndBAndItsSlashAliasRemainOneGenre() {
        Song seed = song("seed", "Ｒ＆Ｂ; R/B; rnb; Rhythm & Blues");
        assertEquals(Set.of("r&b"), GenreRadioSelector.tags(seed));
        assertSame(seed, GenreRadioSelector.matchingSongs(song("anchor", "节奏布鲁斯"), List.of(seed)).get(0));
    }

    @Test public void namedSlashGenreDoesNotBecomeTwoUnrelatedStyles() {
        Song seed = song("seed", "Singer/Songwriter");
        Song same = song("same", "Singer/Songwriter");
        assertEquals(List.of(same), GenreRadioSelector.matchingSongs(seed,
                List.of(song("singer", "Singer"), song("writer", "Songwriter"), same)));
    }

    @Test public void aDetailedTagTakesPrecedenceOverBroadPopOrRock() {
        Song seed = song("seed", "Pop", "Indie Rock");
        Song detailed = song("indie", "独立摇滚");
        assertEquals(List.of(detailed), GenreRadioSelector.matchingSongs(seed,
                List.of(song("pop", "Pop"), song("rock", "Rock"), detailed)));
        assertSame(detailed, select(seed, seed,
                List.of(song("pop", "Pop"), detailed), List.of()));
    }

    @Test public void sameWordInsideAnUnrelatedSubgenreIsNotAnExactMatch() {
        Song seed = song("seed", "Hard Rock");
        assertTrue(GenreRadioSelector.matchingSongs(seed,
                List.of(song("rock", "Rock"), song("indie", "Indie Rock"), song("pop", "Pop Rock"))).isEmpty());
    }

    @Test public void candidateMustMatchBothOriginalStationAndLastPlayedSong() {
        Song anchor = song("anchor", "Indie Rock");
        Song current = song("current", "Indie Rock", "Synth Pop");
        Song continued = song("continued", "Indie Rock");
        assertSame(continued, select(anchor, current,
                List.of(song("drift", "Synth Pop"), continued), List.of()));
        assertNull(select(anchor, song("different-current", "Jazz"), List.of(continued), List.of()));
    }

    @Test public void emptyOrNonMatchingServerResultsNeverFallBackToAnySong() {
        Song seed = song("seed", "Folk");
        assertNull(select(seed, seed, List.of(), List.of()));
        assertNull(select(seed, seed, null, List.of()));
        assertNull(select(seed, seed, List.of(song("rock", "Rock"), song("empty", "")), List.of()));
        assertNull(select(song("untagged", ""), seed, List.of(song("folk", "Folk")), List.of()));
    }

    @Test public void currentTrackAloneIsNotAValidNextSong() {
        Song seed = song("seed", "Folk");
        assertNull(select(seed, seed, List.of(seed, song("seed", "Folk")), List.of()));
    }

    @Test public void nullTracksInvalidIdsAndDuplicatesDoNotEnterThePool() {
        Song seed = song("seed", "Folk");
        Song valid = song("valid", "Folk");
        List<Song> library = Arrays.asList(null, song("", "Folk"), song(null, "Folk"),
                valid, song("valid", "Folk"), song("jazz", "Jazz"));
        assertEquals(List.of(valid), GenreRadioSelector.matchingSongs(seed, library));
        assertSame(valid, select(seed, seed, library, List.of()));
    }

    @Test public void recentlyPlayedSongsAreAvoidedWhenAnotherMatchingSongExists() {
        Song seed = song("seed", "Folk");
        Song recent = song("recent", "Folk");
        Song fresh = song("fresh", "民谣");
        assertSame(fresh, select(seed, seed, List.of(recent, fresh), List.of("recent")));
    }

    @Test public void exhaustedHistoryAllowsOnlyMatchingRepeats() {
        Song seed = song("seed", "Folk");
        Song recent = song("recent", "Folk");
        assertSame(recent, select(seed, seed,
                List.of(song("unrelated-fresh", "Rock"), recent), List.of("recent")));
    }

    @Test public void moreSharedTagsArePreferredWithinTheAvailableFreshPool() {
        Song seed = song("seed", "Pop", "Rock");
        Song close = song("close", "Pop", "Rock");
        Song partial = song("partial", "Pop");
        assertSame(close, select(seed, seed, List.of(partial, close), List.of()));
    }

    @Test public void freshHistoryPreferenceDoesNotOverrideSpecificStyleRequirement() {
        Song seed = song("seed", "Folk", "Acoustic");
        Song matchingRecent = song("recent", "Folk", "Acoustic");
        Song broadFresh = song("broad", "Folk");
        assertSame(matchingRecent, select(seed, seed,
                List.of(broadFresh, matchingRecent), List.of("recent")));
    }

    private static Song select(Song anchor, Song current, List<Song> pool, List<String> history) {
        return GenreRadioSelector.select(anchor, current, pool, history, new Random(7));
    }

    private static Song song(String id, String genre, String... additional) {
        return new Song(id, "fixture", "artist", "album", "", genre, 2020, 180,
                false, "mp3", "audio/mpeg", "", Arrays.asList(additional));
    }
}
