package com.oniimediaworks.wwlprotection;
import com.oniimediaworks.wwlprotection.ChunkProtectionAuthority;
import java.util.*;
public final class ChunkProtectionAuthorityTest {
 public static void main(String[] args){
  var id=new ChunkProtectionAuthority.Identity(UUID.fromString("00000000-0000-0000-0000-000000000001"),-42,"minecraft:overworld","0".repeat(64),-64,319);
  var c=new ChunkProtectionAuthority.Chunk(-1,-2);var initial=new TreeSet<ChunkProtectionAuthority.Chunk>();initial.add(c);
  var a=new ChunkProtectionAuthority(new ChunkProtectionAuthority.Snapshot(id,0,initial));
  if(!a.masksBlock(-1,319,-17)||a.masksBlock(0,319,-17)||a.masksBlock(-1,320,-17))throw new AssertionError("floorDiv or height");
  var ext=new TreeSet<>(initial);ext.add(new ChunkProtectionAuthority.Chunk(0,0));
  a.publishExtension(new ChunkProtectionAuthority.Snapshot(id,1,ext));
  if(!a.isProtectedChunk(0,0)||a.snapshot().protectedChunks().size()!=2)throw new AssertionError("extension");
  try{a.publishExtension(new ChunkProtectionAuthority.Snapshot(id,2,initial));throw new AssertionError("removed protection");}catch(IllegalArgumentException expected){}
  if(!a.snapshot().exportProposalJson().contains("\"authority_status\":\"proposed-runtime\"")||!a.snapshot().exportProposalJson().contains(a.snapshot().revisionSha256()))throw new AssertionError("proposal isolation/digest");
  System.out.print(a.snapshot().exportRuntimeJson());
 }
}
