package com.oniimediaworks.wwlprotection;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import static com.oniimediaworks.wwlprotection.ChunkProtectionAuthority.*;

/** Durable server-owned monotonic registry. Only a loader binding an actual
 * world identity and rules may open it. Close when server stops.
 * No reset or generation adapter is provided by this class. */
public final class ProtectionRegistryStore implements AutoCloseable {
 private static final int MAGIC=0x57575031, MAX_CHUNKS=1_000_000;
 private final Path file,dir;
 private final FileChannel lockChannel;
 private final FileLock lock;
 private final ChunkProtectionAuthority authority;
 private boolean poisoned,closed;

 private ProtectionRegistryStore(Path file,Identity identity) throws IOException {
  this.file=file.toAbsolutePath();dir=this.file.getParent();Files.createDirectories(dir);
  lockChannel=FileChannel.open(dir.resolve(this.file.getFileName()+".lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
  FileLock acquired=null;
  try {
   acquired=lockChannel.tryLock();
   if(acquired==null)throw new IOException("protection registry already owned");
   Snapshot initial=Files.exists(this.file)?read(this.file):new Snapshot(identity,0,new TreeSet<>());
   if(!initial.identity().equals(identity))throw new IOException("protection registry identity/rules mismatch; migration required");
   authority=new ChunkProtectionAuthority(initial);
   if(!Files.exists(this.file))write(initial);
   lock=acquired;
  }catch(IOException|RuntimeException e){
   if(acquired!=null)acquired.release();
   lockChannel.close();throw e;
  }
 }
 /** Read persisted identity for loader startup, validated against independent
  * actual world UID/seed by caller before opening. */
 public static Identity persistedIdentity(Path file)throws IOException{return read(file).identity();}
 public static ProtectionRegistryStore open(Path file,Identity identity) throws IOException{
  return new ProtectionRegistryStore(file,identity);
 }
 private void usable(){if(poisoned||closed)throw new IllegalStateException("protection registry unavailable; suspend resets and generation");}
 public synchronized Snapshot snapshot(){usable();return authority.snapshot();}
 public synchronized boolean masksBlock(int x,int y,int z){usable();return authority.masksBlock(x,y,z);}
 public synchronized Snapshot extend(Collection<Chunk> additions)throws IOException{
  usable();Snapshot old=authority.snapshot();var union=new TreeSet<>(old.protectedChunks());union.addAll(additions);
  if(union.size()>MAX_CHUNKS)throw new IOException("protection chunk cap exceeded");
  if(union.equals(old.protectedChunks()))return old;
  Snapshot next=new Snapshot(old.identity(),Math.addExact(old.revision(),1),union);
  try{write(next);authority.publishExtension(next);return next;}
  catch(IOException|RuntimeException e){poisoned=true;throw e;}
 }
 private static byte[] digest(byte[] data){
  try{return MessageDigest.getInstance("SHA-256").digest(data);}
  catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
 }
 private static byte[] encode(Snapshot s)throws IOException{
  var bytes=new ByteArrayOutputStream();
  try(var out=new DataOutputStream(bytes)){
   var i=s.identity();out.writeInt(MAGIC);out.writeLong(i.worldUid().getMostSignificantBits());out.writeLong(i.worldUid().getLeastSignificantBits());
   out.writeLong(i.seed());out.writeUTF(i.dimension());out.writeUTF(i.rulesSha256());out.writeInt(i.minY());out.writeInt(i.maxY());
   out.writeLong(s.revision());out.writeInt(s.protectedChunks().size());
   for(Chunk c:s.protectedChunks()){out.writeInt(c.x());out.writeInt(c.z());}
  }
  return bytes.toByteArray();
 }
 private static Snapshot read(Path f)throws IOException{
  long size=Files.size(f);if(size<40||size>8L*MAX_CHUNKS+1024)throw new IOException("invalid protection registry length");
  byte[] raw=Files.readAllBytes(f);byte[] data=Arrays.copyOf(raw,raw.length-32);
  if(!MessageDigest.isEqual(digest(data),Arrays.copyOfRange(raw,raw.length-32,raw.length)))throw new IOException("protection registry checksum mismatch");
  try(var in=new DataInputStream(new ByteArrayInputStream(data))){
   if(in.readInt()!=MAGIC)throw new IOException("unknown protection registry format");
   Identity i=new Identity(new UUID(in.readLong(),in.readLong()),in.readLong(),in.readUTF(),in.readUTF(),in.readInt(),in.readInt());
   long revision=in.readLong();int count=in.readInt();
   if(count<0||count>MAX_CHUNKS||in.available()!=count*8)throw new IOException("invalid protection chunk count");
   var set=new TreeSet<Chunk>();
   for(int n=0;n<count;n++)if(!set.add(new Chunk(in.readInt(),in.readInt())))throw new IOException("duplicate protection chunk");
   return new Snapshot(i,revision,set);
  }catch(IllegalArgumentException e){throw new IOException("invalid protection registry",e);}
 }
 private void write(Snapshot s)throws IOException{
  Path tmp=Files.createTempFile(dir,"wwl-protection-",".tmp");
  try{
   byte[] content=encode(s);
   try(var out=Files.newOutputStream(tmp,StandardOpenOption.TRUNCATE_EXISTING)){out.write(content);out.write(digest(content));}
   try(var channel=FileChannel.open(tmp,StandardOpenOption.WRITE)){channel.force(true);}
   Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
   try(var channel=FileChannel.open(dir,StandardOpenOption.READ)){channel.force(true);}
  }finally{Files.deleteIfExists(tmp);}
 }
 @Override public synchronized void close()throws IOException{
  if(!closed){closed=true;try{lock.release();}finally{lockChannel.close();}}
 }
}
