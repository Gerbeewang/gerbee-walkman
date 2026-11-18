package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.net.Uri;


import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Metadata compatibility checks, including the actual getSong response boundary. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class SongGenreMetadataTest {
    private LoopbackSubsonicServer server;
    private final AtomicReference<String> requestedUri = new AtomicReference<>();

    @After public void tearDown() {
        if (server != null) server.close();
    }

    @Test public void legacyConstructorStillExposesItsGenre() {
        Song song = new Song("1", "Title", "Artist", "Album", "", "Folk",
                2000, 180, false, "mp3", "audio/mpeg", "");

        assertEquals("Folk", song.genre);
        assertEquals(List.of("Folk"), song.genres);
    }

    @Test public void mergesLegacyAndOpenSubsonicLabelsWithoutSplittingNames() throws Exception {
        Song song = Song.fromJson(new JSONObject()
                .put("id", "1").put("genre", " Folk ")
                .put("genres", new JSONArray()
                        .put(new JSONObject().put("name", "Folk"))
                        .put("Singer/Songwriter")
                        .put(new JSONObject().put("name", "Acoustic"))));

        assertEquals(" Folk ", song.genre);
        assertEquals(List.of("Folk", "Singer/Songwriter", "Acoustic"), song.genres);
    }

    @Test public void arrayOnlyMetadataSuppliesLegacyDisplayGenre() throws Exception {
        Song song = Song.fromJson(new JSONObject().put("id", "1")
                .put("genres", new JSONArray()
                        .put(new JSONObject().put("name", "民谣"))).put("genre", JSONObject.NULL));

        assertEquals("民谣", song.genre);
        assertEquals(List.of("民谣"), song.genres);
    }

    @Test public void ignoresEmptyNullAndMalformedGenreEntries() throws Exception {
        Song song = Song.fromJson(new JSONObject().put("genre", " \t ")
                .put("genres", new JSONArray()
                        .put(JSONObject.NULL).put(17).put(true).put("")
                        .put("  ").put(new JSONObject())
                        .put(new JSONObject().put("name", JSONObject.NULL))
                        .put(new JSONObject().put("name", 18))
                        .put(" Ambient ").put("Ambient")));

        assertEquals("Ambient", song.genre);
        assertEquals(List.of("Ambient"), song.genres);
    }

    @Test public void absentOrMalformedArraysLeaveAnEmptyGenreList() throws Exception {
        assertTrue(Song.fromJson(new JSONObject()).genres.isEmpty());
        assertTrue(Song.fromJson(new JSONObject().put("genres", "Folk")).genres.isEmpty());
        assertTrue(Song.fromJson(new JSONObject().put("genres", JSONObject.NULL)).genres.isEmpty());
        assertEquals("", Song.fromJson(new JSONObject().put("genre", JSONObject.NULL)).genre);
    }

    @Test public void genreListIsDefensivelyCopiedAndImmutable() {
        List<String> labels = new ArrayList<>(Arrays.asList("Folk", null, "Acoustic"));
        Song song = new Song("1", "Title", "Artist", "Album", "", null,
                2000, 180, false, "mp3", "audio/mpeg", "", labels);
        labels.clear();

        assertEquals(List.of("Folk", "Acoustic"), song.genres);
        assertThrows(UnsupportedOperationException.class, () -> song.genres.add("Rock"));
    }

    @Test public void nullConstructorFieldsRemainSafeToReadAndSerialize() {
        Song song = new Song(null, null, null, null, null, null,
                0, 0, false, null, null, null, null);

        assertEquals("", song.id);
        assertEquals("", song.genre);
        assertEquals("", song.subtitle());
        assertTrue(song.genres.isEmpty());
        assertTrue(Song.fromJson(song.toJson()).genres.isEmpty());
    }

    @Test public void favoriteChangesAndJsonRoundTripPreserveAllGenres() throws Exception {
        Song original = Song.fromJson(new JSONObject().put("id", "1").put("genre", "民谣")
                .put("genres", new JSONArray().put("Acoustic").put("Singer/Songwriter")));
        Song favorite = Song.fromJson(original.withStarred(true).toJson());
        Song restored = Song.fromJson(favorite.withStarred(false).toJson());

        assertTrue(favorite.starred);
        assertFalse(restored.starred);
        assertEquals(original.id, restored.id);
        assertEquals(original.genre, restored.genre);
        assertEquals(original.genres, favorite.genres);
        assertEquals(original.genres, restored.genres);
    }

    @Test public void getSongReturnsFullMetadataForTheRequestedId() throws Exception {
        SubsonicClient client = clientResponding(new JSONObject().put("status", "ok")
                .put("song", new JSONObject().put("id", "track 1")
                        .put("genres", new JSONArray().put("Folk").put("Acoustic"))));

        Song song = client.song("track 1");

        assertEquals("track 1", song.id);
        assertEquals(List.of("Folk", "Acoustic"), song.genres);
        Uri uri = Uri.parse(requestedUri.get());
        assertEquals("/rest/getSong.view", uri.getPath());
        assertEquals("track 1", uri.getQueryParameter("id"));
    }

    @Test public void getSongRejectsMissingSongObject() throws Exception {
        SubsonicClient client = clientResponding(new JSONObject().put("status", "ok"));
        assertThrows(IllegalStateException.class, () -> client.song("1"));
    }

    @Test public void getSongRejectsMismatchedSongId() throws Exception {
        SubsonicClient client = clientResponding(new JSONObject().put("status", "ok")
                .put("song", new JSONObject().put("id", "other")));
        assertThrows(IllegalStateException.class, () -> client.song("1"));
    }

    @Test public void getSongRejectsMissingSongId() throws Exception {
        SubsonicClient client = clientResponding(new JSONObject().put("status", "ok")
                .put("song", new JSONObject().put("title", "Unknown")));
        assertThrows(IllegalStateException.class, () -> client.song("1"));
    }

    @Test public void getSongRejectsEmptyRequestedIdsBeforeOpeningAConnection() {
        SubsonicClient client = new SubsonicClient(new ServerConfig("", "", "", false));
        assertThrows(IllegalArgumentException.class, () -> client.song(null));
        assertThrows(IllegalArgumentException.class, () -> client.song(""));
        assertThrows(IllegalArgumentException.class, () -> client.song(" \t "));
    }

    private SubsonicClient clientResponding(JSONObject response) throws Exception {
        String body = new JSONObject().put("subsonic-response", response).toString();
        server = new LoopbackSubsonicServer(uri -> {
            requestedUri.set(uri);
            return body;
        });
        return new SubsonicClient(new ServerConfig(
                "http://127.0.0.1:" + server.port(), "test", "test", false));
    }
}
