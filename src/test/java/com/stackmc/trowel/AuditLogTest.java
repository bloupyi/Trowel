package com.stackmc.trowel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AuditLogTest {

    @Test
    @DisplayName("Each day gets its own file, lines keep their order")
    void rotatesDaily(@TempDir Path dir) throws Exception {
        AuditLog log = new AuditLog(dir, ZoneOffset.UTC, Logger.getAnonymousLogger());
        log.write(Instant.parse("2026-12-13T23:59:58Z"), "a edit");
        log.write(Instant.parse("2026-12-13T23:59:59Z"), "b undo");
        log.write(Instant.parse("2026-12-14T00:00:01Z"), "c redo");
        log.close();

        assertEquals(List.of("2026-12-13 23:59:58 a edit", "2026-12-13 23:59:59 b undo"),
                Files.readAllLines(dir.resolve("2026-12-13.log")));
        assertEquals(List.of("2026-12-14 00:00:01 c redo"), Files.readAllLines(dir.resolve("2026-12-14.log")));
    }

    @Test
    @DisplayName("A restart appends to the day's file")
    void appends(@TempDir Path dir) throws Exception {
        for (String line : List.of("first", "second")) {
            AuditLog log = new AuditLog(dir, ZoneOffset.UTC, Logger.getAnonymousLogger());
            log.write(Instant.parse("2026-12-13T10:00:00Z"), line);
            log.close();
        }
        assertEquals(List.of("2026-12-13 10:00:00 first", "2026-12-13 10:00:00 second"),
                Files.readAllLines(dir.resolve("2026-12-13.log")));
    }

    @Test
    @DisplayName("A typed command cannot break onto a new line or close its quotes")
    void quotes() {
        assertEquals("\"//set a\\\" b\\nc\"", AuditLog.quote("//set a\" b\nc"));
    }
}
