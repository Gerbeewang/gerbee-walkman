package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35}, manifest = Config.NONE)
public class MediaDiagnosticsTest {
    @Before
    public void setUp() {
        MediaDiagnostics.clear();
    }

    @After
    public void tearDown() {
        MediaDiagnostics.clear();
    }

    @Test
    public void reportIdentifiesInstalledBuildAndDeviceWithoutAnyRecordedEvents() {
        String report = MediaDiagnostics.report();
        assertTrue(report.contains("version=" + BuildConfig.VERSION_NAME));
        assertTrue(report.contains("versionCode=" + BuildConfig.VERSION_CODE));
        assertTrue(report.contains("Android SDK=" + Build.VERSION.SDK_INT));
        assertTrue(report.contains("manufacturer=" + Build.MANUFACTURER));
        assertTrue(report.contains("model=" + Build.MODEL));
        assertTrue(report.contains("startedOrClearedAt="));
        assertTrue(report.contains("keyEventCount=0 commandCount=0"));
        assertTrue(report.contains("retainedRecords=0 totalRecords=0 capacity=120"));
    }

    @Test
    public void keepsExactlyCapacityAndEvictsOnlyOldestEntryWhenCapacityIsExceeded() {
        for (int i = 1; i <= 120; i++) MediaDiagnostics.record("state", "entry=" + i);
        String full = MediaDiagnostics.report();
        assertEquals(120, eventLines(full).size());
        assertTrue(eventLines(full).get(0).endsWith("entry=1"));
        assertTrue(eventLines(full).get(119).endsWith("entry=120"));

        MediaDiagnostics.record("state", "entry=121");
        String overflow = MediaDiagnostics.report();
        assertEquals(120, eventLines(overflow).size());
        assertTrue(eventLines(overflow).get(0).startsWith("#2 "));
        assertTrue(eventLines(overflow).get(0).endsWith("entry=2"));
        assertTrue(eventLines(overflow).get(119).endsWith("entry=121"));
        assertTrue(overflow.contains("retainedRecords=120 totalRecords=121"));
    }

    @Test
    public void countersSurviveEvictionOfTheirCorrespondingEvents() {
        MediaDiagnostics.recordKey("callback", new KeyEvent(KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_MEDIA_NEXT), "com.android.bluetooth");
        MediaDiagnostics.recordCommand("next", "com.android.bluetooth");
        for (int i = 0; i < 120; i++) MediaDiagnostics.record("state", "loading=false");

        String report = MediaDiagnostics.report();
        assertTrue(report.contains("keyEventCount=1 commandCount=1"));
        assertTrue(report.contains("retainedRecords=120 totalRecords=122"));
        assertFalse(report.contains("[key]"));
        assertFalse(report.contains("[command]"));
    }

    @Test
    public void unknownKeysAndKeyUpKeepAllDiagnosticFields() {
        KeyEvent unknown = new KeyEvent(100L, 200L, KeyEvent.ACTION_UP,
                10001, 3, 0, 7, 41, 0, InputDevice.SOURCE_KEYBOARD);
        MediaDiagnostics.recordKey("receiver", unknown, "com.android.bluetooth");
        String report = MediaDiagnostics.report();
        assertTrue(report.contains("keyEventCount=1 commandCount=0"));
        assertTrue(report.contains("route=receiver"));
        assertTrue(report.contains("keyCode=10001"));
        assertTrue(report.contains("keyName=" + KeyEvent.keyCodeToString(10001)));
        assertTrue(report.contains("action=ACTION_UP repeat=3"));
        assertTrue(report.contains("source=0x" + Integer.toHexString(InputDevice.SOURCE_KEYBOARD)));
        assertTrue(report.contains("scanCode=41 controller=com.android.bluetooth"));
    }

    @Test
    public void missingEventIsVisibleWithoutCountingItAsAReceivedKey() {
        MediaDiagnostics.recordKey("receiver", null, null);
        String report = MediaDiagnostics.report();
        assertTrue(report.contains("event=missing controller=unknown"));
        assertTrue(report.contains("keyEventCount=0 commandCount=0"));
        assertTrue(report.contains("retainedRecords=1 totalRecords=1"));
    }

    @Test
    public void clearDropsHistoryCountersAndSequenceNumbers() {
        MediaDiagnostics.recordKey("callback", new KeyEvent(KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_MEDIA_PLAY), null);
        MediaDiagnostics.recordCommand("play", null);
        MediaDiagnostics.clear();

        String cleared = MediaDiagnostics.report();
        assertTrue(cleared.contains("keyEventCount=0 commandCount=0"));
        assertTrue(cleared.contains("retainedRecords=0 totalRecords=0"));
        assertTrue(eventLines(cleared).isEmpty());

        MediaDiagnostics.record("state", "after_clear");
        assertTrue(eventLines(MediaDiagnostics.report()).get(0).startsWith("#1 "));
    }

    @Test
    public void fieldsCannotInjectExtraLogLinesAndLongDetailsAreBounded() {
        MediaDiagnostics.recordCommand("next\n[command] injected", "package\r\nname");
        StringBuilder large = new StringBuilder();
        for (int i = 0; i < 10000; i++) large.append('x');
        MediaDiagnostics.record("state", large.toString());
        List<String> events = eventLines(MediaDiagnostics.report());
        assertEquals(2, events.size());
        assertTrue(events.get(0).contains("next [command] injected controller=package  name"));
        assertTrue(events.get(1).length() < 700);
    }

    @Test
    public void concurrentEntryPointsDoNotLoseCountsOrExceedCapacity() throws Exception {
        int threadCount = 4;
        int entriesPerThread = 100;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (int worker = 0; worker < threadCount; worker++) {
            Thread thread = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                for (int i = 0; i < entriesPerThread; i++) {
                    MediaDiagnostics.recordKey("callback", new KeyEvent(KeyEvent.ACTION_DOWN,
                            KeyEvent.KEYCODE_MEDIA_NEXT), "com.android.bluetooth");
                    MediaDiagnostics.recordCommand("next", "com.android.bluetooth");
                    MediaDiagnostics.report();
                }
            });
            threads.add(thread);
            thread.start();
        }
        start.countDown();
        for (Thread thread : threads) {
            thread.join(10000);
            assertFalse("diagnostic worker did not complete", thread.isAlive());
        }
        String report = MediaDiagnostics.report();
        assertTrue(report.contains("keyEventCount=400 commandCount=400"));
        assertTrue(report.contains("retainedRecords=120 totalRecords=800"));
        List<String> events = eventLines(report);
        assertEquals(120, events.size());
        assertTrue(events.get(0).startsWith("#681 "));
        assertTrue(events.get(119).startsWith("#800 "));
    }

    private static List<String> eventLines(String report) {
        List<String> events = new ArrayList<>();
        for (String line : report.split("\n")) {
            if (line.startsWith("#")) events.add(line);
        }
        return events;
    }
}
