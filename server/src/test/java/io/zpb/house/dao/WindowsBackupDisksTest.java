package io.zpb.house.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class WindowsBackupDisksTest {
    private static final String DATA = "10101010-0000-4000-8000-000000000001";
    private static final String INTERNAL = "10101010-0000-4000-8000-000000000002";
    private static final String EXTERNAL = "10101010-0000-4000-8000-000000000003";
    private static final String SOURCE = "* " + DATA + " 0 17 0 R 0\n";

    @Test
    void excludesEveryPartitionOnDataDiskAndPrefersInternalStorage() throws Exception {
        var rows = SOURCE
                + "C " + DATA + " 0 17 600 W 1\n"
                + "D " + INTERNAL + " 0 17 600 W 2\n"
                + "E " + EXTERNAL + " 1 7 9000000000 W 4294967295\n"
                + "F " + INTERNAL + " 2 11 500 W 3\n";
        var result = WindowsBackupDisks.parse(rows);
        assertEquals(-1, result.serials().get(EXTERNAL));
        assertEquals(
                List.of(
                        new BackupDisks.Volume(Path.of("F:\\"), INTERNAL, 500L, false),
                        new BackupDisks.Volume(Path.of("E:\\"), EXTERNAL, 9000000000L, true)),
                result.volumes());
    }

    @Test
    void driveLetterChangesNeverReassignTheStoredVolumeIdentity() throws Exception {
        var initial = WindowsBackupDisks.parse(SOURCE + "E " + EXTERNAL + " 1 7 900 W 3\n");
        var swapped = WindowsBackupDisks.parse(
                SOURCE + "E " + INTERNAL + " 1 11 800 W 2\n" + "G " + EXTERNAL + " 3 7 700 W 3\n");
        var old = initial.volumes().getFirst();
        assertTrue(initial.contains(old));
        assertFalse(swapped.contains(old));
        assertEquals(
                Path.of("G:\\"),
                swapped.volumes().stream()
                        .filter(v -> v.id().equals(old.id()))
                        .findFirst()
                        .orElseThrow()
                        .root());
    }

    @Test
    void rejectsUnverifiedSourceAndSkipsReadOnlyNetworkAndVirtualTargets() throws Exception {
        for (int bus : List.of(0, 1, 8, 9, 14, 15, 16)) {
            assertTrue(WindowsBackupDisks.parse(SOURCE + "E " + EXTERNAL + " 2 " + bus + " 900 W 3\n")
                    .volumes()
                    .isEmpty());
            var source = "* " + DATA + " 0 " + bus + " 0 R 0\n";
            assertThrows(
                    IOException.class, () -> WindowsBackupDisks.parse(source + "E " + EXTERNAL + " 2 7 900 W 3\n"));
        }
        assertTrue(WindowsBackupDisks.parse(SOURCE + "E " + EXTERNAL + " 2 7 900 R 3\n")
                .volumes()
                .isEmpty());
        assertTrue(WindowsBackupDisks.parse(SOURCE + "E " + DATA + " 2 7 900 W 3\n")
                .volumes()
                .isEmpty());
    }

    @Test
    void invalidResponsesCannotFallBackToDriveLetterMatching() {
        for (String text : List.of(
                "",
                "E " + EXTERNAL + " 1 7 20 W 3",
                SOURCE + SOURCE,
                SOURCE + "C: bad 1 7 500 W 3",
                SOURCE + "\\\\server\\docs " + EXTERNAL + " 1 7 20 W 3",
                SOURCE + "D " + INTERNAL + " 1 7 -1 W 2",
                SOURCE + "E " + EXTERNAL + " 1 7 20 W 4294967296")) {
            assertThrows(IOException.class, () -> WindowsBackupDisks.parse(text));
        }
    }
}
