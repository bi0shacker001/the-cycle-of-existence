package com.oniimediaworks.wwlprotection;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/**
 * Loader-neutral runtime authority for permanent whole-chunk protection.
 * The exact same immutable snapshot must be used by Cycle direct-reset
 * admission/commit and by the world/trail planner. Not a certification gate.
 * Persistence, server-thread ownership and migration are adapter duties.
 */
public final class ChunkProtectionAuthority {
 public record Chunk(int x,int z) implements Comparable<Chunk> {
  public Chunk {if(Math.abs((long)x)>1_875_000 || Math.abs((long)z)>1_875_000)throw new IllegalArgumentException("chunk outside world");}
  public static Chunk atBlock(int x,int z){return new Chunk(Math.floorDiv(x,16),Math.floorDiv(z,16));}
  public int compareTo(Chunk other){int c=Integer.compare(x,other.x);return c!=0?c:Integer.compare(z,other.z);}
 }
 public record Identity(UUID worldUid,long seed,String dimension,String rulesSha256,int minY,int maxY) {
  public Identity {
   Objects.requireNonNull(worldUid);if(!"minecraft:overworld".equals(dimension)||minY!=-64||maxY!=319)throw new IllegalArgumentException("unqualified dimension");
   if(rulesSha256==null||!rulesSha256.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("missing rules digest");
  }
 }
 public record Snapshot(Identity identity,long revision,SortedSet<Chunk> protectedChunks) {
  public Snapshot {
   Objects.requireNonNull(identity);if(revision<0)throw new IllegalArgumentException("negative revision");
   protectedChunks=Collections.unmodifiableSortedSet(new TreeSet<>(protectedChunks));
  }
  public boolean isProtectedChunk(int cx,int cz){return protectedChunks.contains(new Chunk(cx,cz));}
  public boolean masksBlock(int x,int y,int z){return y>=identity.minY()&&y<=identity.maxY()&&protectedChunks.contains(Chunk.atBlock(x,z));}
  /** JSON fields exactly match the Python trail adapter's canonical revision digest. */
  private String semanticJson(){
   StringBuilder b=new StringBuilder("{\"dimension\":\"").append(identity.dimension())
     .append("\",\"dimension_build_y\":[").append(identity.minY()).append(',').append(identity.maxY())
     .append("],\"protected_chunks\":[");
   boolean first=true;
   for(Chunk c:protectedChunks){if(!first)b.append(',');first=false;b.append('[').append(c.x()).append(',').append(c.z()).append(']');}
   return b.append("],\"provider\":\"wwl-cycle-chunks-v1\",\"region_revision\":").append(revision)
    .append(",\"rules_sha256\":\"").append(identity.rulesSha256()).append("\",\"schema_version\":1,\"world_seed\":")
    .append(identity.seed()).append(",\"world_uid\":\"").append(identity.worldUid()).append("\"}\n").toString();
  }
  public String revisionSha256(){
   try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(semanticJson().getBytes(StandardCharsets.UTF_8)));}
   catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
  }
  /** Tentative geometry planning only. Cannot authorize native writes. */
  public String exportProposalJson(){
   String s=semanticJson().stripTrailing();
   return s.substring(0,s.length()-1)+",\"authority_status\":\"proposed-runtime\",\"cycle_region_revision_sha256\":\""+revisionSha256()+"\"}\n";
  }
  /** Active server adapter only; caller must bind current world and rules. */
  public String exportRuntimeJson(){
   String s=semanticJson().stripTrailing();
   return s.substring(0,s.length()-1)+",\"authority_status\":\"active-runtime\",\"cycle_region_revision_sha256\":\""+revisionSha256()+"\"}\n";
  }
 }
 private volatile Snapshot current;
 public ChunkProtectionAuthority(Snapshot initial){current=Objects.requireNonNull(initial);}
 public Snapshot snapshot(){return current;}
 public boolean isProtectedChunk(int cx,int cz){return current.isProtectedChunk(cx,cz);}
 public boolean masksBlock(int x,int y,int z){return current.masksBlock(x,y,z);}
 /**
  * Commit seed-derived protected region additions before any authored city,
  * wall or trail generation. The trusted server adapter must persist the
  * candidate atomically and invalidate any pending Cycle work using the
  * old revision before publishing. Removal is explicit migration only.
  */
 public synchronized void publishExtension(Snapshot candidate) {
  Objects.requireNonNull(candidate);Snapshot before=current;
  if(!candidate.identity().equals(before.identity())||candidate.revision()!=before.revision()+1)
    throw new IllegalArgumentException("protection identity/revision mismatch");
  if(!candidate.protectedChunks().containsAll(before.protectedChunks()))
    throw new IllegalArgumentException("implicit removal of permanent protection");
  current=candidate;
 }
}
