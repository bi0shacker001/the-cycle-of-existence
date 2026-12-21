package com.oniimediaworks.worldcycle;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class AmnesiacEpochPolicyTest {
    private static AmnesiacEpochPolicy.Chunk chunk(int x,int z) { return new AmnesiacEpochPolicy.Chunk(x,z); }
    private static void check(boolean condition,String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    public static void main(String[] args) {
        long[] seeds={99,99,44,88};
        int[] intervals={15_000,30_000,19_000};
        AtomicInteger seedIndex=new AtomicInteger(), intervalIndex=new AtomicInteger();
        var p = new AmnesiacEpochPolicy(100,3,() -> seeds[seedIndex.getAndIncrement()], () -> intervals[intervalIndex.getAndIncrement()]);
        check(p.epoch().number()==0 && p.epoch().seed()==99 && p.epoch().changesAt()==15_100,"first fixed fixture interval");
        check(AmnesiacEpochPolicy.Chunk.atBlock(-1,-17).equals(chunk(-1,-2)),"negative coordinate conversion");
        var pins = p.replacePlayerPins(List.of(chunk(0,0),chunk(2,0)));
        check(pins.size()==15 && pins.containsAll(List.of(chunk(-1,-1),chunk(1,1),chunk(3,1))),"union includes eight neighbors and overlap");
        check(!pins.contains(chunk(4,1)),"no radius creep");
        var farJob = p.begin(chunk(10,10),false).orElseThrow();
        var closeJob = p.begin(chunk(-1,-1),false).orElseThrow();
        var another = p.begin(chunk(0,0),false).orElseThrow();
        check(p.inFlight()==3 && p.begin(chunk(5,5),false).isEmpty(),"bounded queue");
        check(p.begin(chunk(10,10),false).isEmpty() && p.begin(chunk(12,12),true).isEmpty(),"no duplicate or resident replacement");
        check(!p.advance(15_099) && p.advance(15_100),"roll only at deadline");
        check(p.epoch().number()==1 && p.epoch().seed()==44 && p.epoch().changesAt()==45_100,"repeated seed rejected and upper duration inclusive");
        check(p.retention(chunk(0,0),0,false)==AmnesiacEpochPolicy.Retention.PLAYER_BUFFER,"occupied old chunk holds after roll");
        check(p.retention(chunk(1,1),0,false)==AmnesiacEpochPolicy.Retention.PLAYER_BUFFER,"diagonal old chunk holds after roll");
        check(p.retention(chunk(4,1),0,true)==AmnesiacEpochPolicy.Retention.ENGINE_HOLD,"out-of-buffer engine hold remains");
        check(p.retention(chunk(4,1),-1,false)==AmnesiacEpochPolicy.Retention.ENGINE_HOLD,"unknown resident epoch is conservatively held");
        check(p.retention(chunk(4,1),0,false)==AmnesiacEpochPolicy.Retention.MAY_UNLOAD,"stale unheld outside buffer");
        check(p.retention(chunk(4,1),1,false)==AmnesiacEpochPolicy.Retention.CURRENT_EPOCH,"current epoch outside buffer isn't a forced release");
        check(p.retention(chunk(10,10),0,false)==AmnesiacEpochPolicy.Retention.GENERATING,"old worker remains counted until completed");
        check(p.inFlight()==3,"roll cannot free a real worker's capacity");
        check(!p.authorizeFinished(farJob,false),"reject old job outside buffer");
        check(p.authorizeFinished(closeJob,false),"allow generation already needed for pinned ungenerated space");
        check(!p.authorizeFinished(closeJob,false) && !p.authorizeFinished(another,true),"no replay and no overwrite");
        p.replacePlayerPins(List.of(chunk(20,20)));
        check(p.retention(chunk(0,0),0,false)==AmnesiacEpochPolicy.Retention.MAY_UNLOAD,"old buffer releases after movement");
        var reentry=p.begin(chunk(0,0),false).orElseThrow();
        check(reentry.epoch().seed()==44,"forgotten location gets current seed when generated");
        check(p.finishedWithoutResult(reentry) && !p.finishedWithoutResult(reentry),"cancel after worker acknowledgment only");
        check(p.advance(120_000) && p.epoch().number()==2 && p.epoch().changesAt()==139_000,"one rollover after stall, not synthetic catch-up");
        p.replacePlayerPins(List.of());
        check(p.playerPins().isEmpty(),"last player leaves no pins");
    }
}
