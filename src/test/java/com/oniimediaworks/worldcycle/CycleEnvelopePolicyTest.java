package com.oniimediaworks.worldcycle;
import static com.oniimediaworks.wwlprotection.ChunkProtectionAuthority.*;
public final class CycleEnvelopePolicyTest{
 public static void main(String[] args)throws Exception{
  var mask=CycleProtectionRuntime.envelope(new int[]{-3,2,-7,0},100);
  if(mask.size()!=20*22||!mask.contains(new Chunk(-10,-14))||!mask.contains(new Chunk(9,7))||mask.contains(new Chunk(10,7)))
   throw new AssertionError("exact inclusive negative chunk envelope with ceil padding");
  try{CycleProtectionRuntime.envelope(new int[]{-3,2,-7,0},99);throw new AssertionError("short padding");}catch(java.io.IOException expected){}
  try{CycleProtectionRuntime.envelope(new int[]{-1875000,0,0,0},100);throw new AssertionError("outside world");}catch(java.io.IOException expected){}
  System.out.println("PASS actual envelope policy exact signed chunk bounds");
 }
}
