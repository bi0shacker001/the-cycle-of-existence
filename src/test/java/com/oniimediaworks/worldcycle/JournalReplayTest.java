package com.oniimediaworks.worldcycle;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;

/** Run with gradle journalReplayTest on designated build infrastructure. */
public final class JournalReplayTest {
    private static final long A = 12345L, B = -23456L;

    public static void main(String[] args) throws IOException {
        Path dir = Files.createTempDirectory("worldcycle-journal-");
        Path path = dir.resolve("dirty.wal");
        try {
            try (Journal j = new Journal(path)) {
                j.mark(A);
                j.mark(A);
                require(j.dirty.equals(Set.of(A)), "dirty keys deduplicate");
                require(Files.size(path) == Journal.RECORD, "repeat writes do not fsync a new record");
                j.cycle(1000);
                require(j.pending.equals(Set.of(A)) && j.dirty.isEmpty(),"cycle enrolls dirty chunks");
                j.mark(A); // In-tick or later edits after A entered its first reset.
                j.mark(B);
            }
            // Emulate a crash while appending: the trailing partial record must not add data.
            Files.write(path,new byte[] {0x57,0x43},StandardOpenOption.APPEND);
            try (Journal j = new Journal(path)) {
                require(j.lastCycle == 1000 && j.pending.equals(Set.of(A)) && j.dirty.equals(Set.of(A,B)),
                        "replay after partial append");
                j.cycle(2000);
                require(j.pending.equals(Set.of(A,B)) && j.dirty.equals(Set.of(A)),
                        "don't consume a newer dirty epoch of an outstanding chunk");
                j.ack(A);
            }
            try (Journal j = new Journal(path)) {
                require(j.pending.equals(Set.of(B)) && j.dirty.equals(Set.of(A)), "ack preserves later dirtiness");
                j.cycle(3000);
                require(j.pending.equals(Set.of(A,B)) && j.dirty.isEmpty(), "new cycle can now enroll A");
            }
            testifyModes(dir);
            byte[] bytes = Files.readAllBytes(path);
            bytes[10] ^= 1;
            Files.write(path,bytes,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE);
            try (Journal ignored = new Journal(path)) {
                throw new AssertionError("Corrupt full record accepted");
            } catch (IOException expected) {
                require(expected.getMessage().contains("checksum"), "wrong journal failure");
            }
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(dir);
        }
    }

    private static void testifyModes(Path dir) throws IOException {
        Path path = dir.resolve("mode.wal");
        long latest = CycleMode.conservativeStamp(1234L);
        require(latest == 2000L && CycleMode.conservativeStamp(1235L)==latest, "quiet stamp remains conservative and bucketed");
        try {
            try (Journal j = new Journal(path)) {
                require(j.markAt(A,latest) && !j.markAt(A,latest), "duplicates in one quiet bucket aren't rewritten");
                j.mark(B);
                j.selectiveCycle(111L,k -> k==B);
                require(j.pending.equals(Set.of(B)) && j.dirty.equals(Set.of(A)),
                        "random cadence leaves unselected dirty data out of the queue");
            }
            // Simulate a crash after a complete T record but before its M coordinate record.
            ByteBuffer torn = ByteBuffer.allocate(Journal.RECORD);
            torn.putInt(Journal.MAGIC).put((byte)'T').putLong(9999L);
            CRC32 crc = new CRC32();
            crc.update(torn.array(),0,Journal.RECORD-4);
            torn.putInt((int)crc.getValue());
            Files.write(path,torn.array(),StandardOpenOption.APPEND);
            try (Journal j = new Journal(path)) {
                require(j.timestamps.get(A) == latest && j.lastCycle == 111L,
                        "quiet deadline and selective cadence survive restart; dangling timestamp cannot be reused");
                require(j.queue(A), "progressive may enroll the quiet key");
                require(j.markAt(A,latest+1000L) && !j.queue(A),
                        "fresh edits to the same pending key must wait for its existing job");
                j.ack(A);
                require(j.timestamps.get(A)==latest+1000L && j.dirty.contains(A),
                        "pending acknowledgment preserves a newer quiet deadline");
            }
        } finally { Files.deleteIfExists(path); }
        require(CycleMode.parse("rANDOM") == CycleMode.RANDOM,"case-insensitive mode");
        require(!CycleMode.RANDOM.includes(5,27,A,0) && CycleMode.RANDOM.includes(5,27,A,100),"selection endpoints");
        int selected = 0, alternate = 0;
        for (long z=-50;z<50;z++) for (long x=-50;x<50;x++) {
            long key = (x & 0xffffffffL) | (z << 32);
            boolean a = CycleMode.RANDOM.includes(12345L,789L,key,20);
            require(a == CycleMode.RANDOM.includes(12345L,789L,key,20),"stable signed-coordinate selection");
            if (a) selected++;
            if (a != CycleMode.RANDOM.includes(12345L,790L,key,20)) alternate++;
        }
        require(selected>1700 && selected<2300 && alternate>2500,"selection spread and salt independence");
    }

    private static void require(boolean check, String message) {
        if (!check) throw new AssertionError(message);
    }
}
