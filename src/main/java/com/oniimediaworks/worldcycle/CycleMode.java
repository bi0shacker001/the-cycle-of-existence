package com.oniimediaworks.worldcycle;

import java.util.Locale;

enum CycleMode {
    PROGRESSIVE, RANDOM, PROTECTIVE, AMNESIAC;

    static CycleMode parse(String value) {
        return valueOf(value.trim().toUpperCase(Locale.ROOT));
    }

    // Stable selection over the signed coordinate bit pattern; not derived from load order or edits.
    boolean includes(long seed,long salt,long chunkKey,int percent) {
        if (this != RANDOM) return true;
        long v = (chunkKey ^ Long.rotateLeft(seed,29) ^ salt) + 0x9e3779b97f4a7c15L;
        v = (v ^ (v >>> 30)) * 0xbf58476d1ce4e5b9L;
        v = (v ^ (v >>> 27)) * 0x94d049bb133111ebL;
        v ^= v >>> 31;
        return Long.remainderUnsigned(v,100) < percent;
    }

    static long conservativeStamp(long millis) {
        return Math.floorDiv(millis,1000) * 1000 + 1000;
    }
}
