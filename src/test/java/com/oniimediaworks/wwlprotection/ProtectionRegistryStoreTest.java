package com.oniimediaworks.wwlprotection;
import com.oniimediaworks.wwlprotection.ProtectionRegistryStore;
import static com.oniimediaworks.wwlprotection.ChunkProtectionAuthority.*;
import java.nio.file.*;
import java.util.*;
import java.io.IOException;
public final class ProtectionRegistryStoreTest{
 public static void main(String[] args)throws Exception{
  Path dir=Files.createTempDirectory("wwl-protection-test"),file=dir.resolve("authority.bin");
  Identity id=new Identity(UUID.randomUUID(),-42,"minecraft:overworld","0".repeat(64),-64,319);
  Chunk negative=new Chunk(-1,-2),positive=new Chunk(0,0);
  try{
   try(var s=ProtectionRegistryStore.open(file,id)){
    if(s.snapshot().revision()!=0||s.masksBlock(-1,70,-17))throw new AssertionError("empty registry");
    s.extend(List.of(negative));s.extend(List.of(negative));
    if(s.snapshot().revision()!=1||!s.masksBlock(-1,70,-17))throw new AssertionError("monotonic");
   }
   try(var s=ProtectionRegistryStore.open(file,id)){
    if(s.snapshot().revision()!=1||!s.masksBlock(-1,70,-17))throw new AssertionError("restart");
    s.extend(List.of(positive));if(s.snapshot().revision()!=2||s.snapshot().protectedChunks().size()!=2)throw new AssertionError("extend");
   }
   Identity other=new Identity(id.worldUid(),id.seed(),"minecraft:overworld","1".repeat(64),-64,319);
   try(var bad=ProtectionRegistryStore.open(file,other)){throw new AssertionError("wrong rules admitted");}catch(IOException expected){}
   byte[] bytes=Files.readAllBytes(file);bytes[bytes.length-1]^=1;Files.write(file,bytes);
   try(var bad=ProtectionRegistryStore.open(file,id)){throw new AssertionError("corrupt registry admitted");}catch(IOException expected){}
   System.out.println("PASS durable registry restart, extension, identity and corruption");
  }finally{try(var files=Files.walk(dir)){for(Path p:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
 }
}
