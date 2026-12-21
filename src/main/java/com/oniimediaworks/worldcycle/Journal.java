package com.oniimediaworks.worldcycle;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.CRC32;

import static java.nio.file.StandardOpenOption.*;

// Fixed-length write-ahead records. Partial final records are never applied.
final class Journal implements AutoCloseable {
    static final int MAGIC = 0x57435931, RECORD = 17;
    private final FileChannel file;
    final Set<Long> dirty = new LinkedHashSet<>(), pending = new LinkedHashSet<>();
    final Map<Long,Long> timestamps = new HashMap<>();
    private Long stamp;
    long lastCycle;

    Journal(Path path) throws IOException {
        file = FileChannel.open(path, CREATE, READ, WRITE);
        try {
            long whole = file.size() / RECORD * RECORD;
            ByteBuffer record = ByteBuffer.allocate(RECORD);
            while (file.position() < whole) {
                record.clear();
                while (record.hasRemaining()) if (file.read(record) < 0) throw new IOException("Short journal read");
                record.flip();
                if (record.getInt() != MAGIC) throw new IOException("Invalid cycle journal header");
                byte op = record.get();
                long value = record.getLong();
                if (crc(record.array()) != record.getInt()) throw new IOException("Cycle journal checksum mismatch");
                apply(op, value);
            }
            // A timestamp not followed by its coordinate is incomplete even when it is a whole record.
            if (stamp != null) {
                stamp = null;
                whole -= RECORD;
                file.position(whole);
            }
            if (file.size() != whole) {
                file.truncate(whole);
                file.force(true);
            }
        } catch (IOException | RuntimeException e) { file.close(); throw e; }
    }

    private static int crc(byte[] record) {
        CRC32 crc = new CRC32();
        crc.update(record, 0, RECORD - 4);
        return (int) crc.getValue();
    }

    private void apply(byte op, long value) throws IOException {
        if (stamp != null && op != 'M') throw new IOException("Unexpected record after a mutation timestamp");
        switch (op) {
            case 'D' -> dirty.add(value);
            case 'T' -> stamp = value;
            case 'M' -> {
                if (stamp == null) throw new IOException("Mutation lacks timestamp");
                dirty.add(value);
                timestamps.put(value,stamp);
                stamp = null;
            }
            case 'C' -> {
                // Original unconditional PROTECTIVE cadence format. Do not absorb newer edits to a pending key.
                dirty.removeIf(key -> {
                    if (!pending.add(key)) return false;
                    timestamps.remove(key);
                    return true;
                });
                lastCycle = value;
            }
            case 'Q' -> {
                if (!pending.contains(value) && dirty.remove(value)) {
                    timestamps.remove(value);
                    pending.add(value);
                }
            }
            case 'S' -> lastCycle = value;
            case 'A' -> pending.remove(value);
            default -> throw new IOException("Unknown cycle journal record");
        }
    }

    private void write(byte op,long value) throws IOException {
        ByteBuffer record = ByteBuffer.allocate(RECORD);
        record.putInt(MAGIC).put(op).putLong(value).putInt(crc(record.array())).flip();
        while (record.hasRemaining()) file.write(record);
    }

    private void append(byte op, long value) throws IOException {
        write(op,value);
        file.force(true);
        apply(op, value);
    }

    void mark(long key) throws IOException { if (!dirty.contains(key)) append((byte)'D', key); }
    boolean markAt(long key,long when) throws IOException {
        if (timestamps.getOrDefault(key,Long.MIN_VALUE) >= when) return false;
        write((byte)'T',when);
        write((byte)'M',key);
        file.force(true);
        apply((byte)'T',when);
        apply((byte)'M',key);
        return true;
    }
    void cycle(long timestamp) throws IOException { append((byte)'C', timestamp); }
    boolean queue(long key) throws IOException {
        if (!dirty.contains(key) || pending.contains(key)) return false;
        append((byte)'Q',key);
        return true;
    }
    void selectiveCycle(long timestamp,java.util.function.LongPredicate select) throws IOException {
        List<Long> selected = dirty.stream().filter(key -> !pending.contains(key) && select.test(key)).toList();
        for (long key : selected) write((byte)'Q',key);
        write((byte)'S',timestamp);
        file.force(true);
        for (long key : selected) apply((byte)'Q',key);
        apply((byte)'S',timestamp);
    }
    void cadence(long timestamp) throws IOException { append((byte)'S',timestamp); }
    void ack(long key) throws IOException { if (pending.contains(key)) append((byte)'A', key); }
    @Override public void close() throws IOException { file.close(); }
}
