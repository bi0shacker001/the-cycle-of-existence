package com.oniimediaworks.worldcycle.api;
import com.oniimediaworks.worldcycle.AmnesiacRuntime;
import net.minecraft.server.level.ServerLevel;
public enum AmnesiaPolicy {
    STABLE, AMNESIAC, CHAOTIC;
    public static AmnesiaPolicy query(ServerLevel level) { return AmnesiacRuntime.policy(level); }
}
