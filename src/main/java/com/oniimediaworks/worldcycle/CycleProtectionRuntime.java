package com.oniimediaworks.worldcycle;

import com.oniimediaworks.wwlprotection.ProtectionRegistryStore;
import static com.oniimediaworks.wwlprotection.ChunkProtectionAuthority.*;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import net.minecraft.server.MinecraftServer;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelResource;

/** Server-internal WWL authority bridge, deliberately not a player command.
 * A persistent world-folder UUID independently binds identity from the
 * actual loaded world. WWL supplies its active world-rules digest. */
final class CycleProtectionRuntime {
 private static volatile Binding binding;
 private static volatile boolean failed;
 private static Proposal pending;
 private record Proposal(MinecraftServer server,Snapshot snapshot,int paddingBlocks,long baseRevision){}

 private static final ReentrantReadWriteLock publication=new ReentrantReadWriteLock();
 private record Binding(MinecraftServer server,ServerLevel world,ProtectionRegistryStore store){}
 private static Path data(ServerLevel level){return level.getServer().getWorldPath(LevelResource.ROOT).resolve("worldcycle");}
 private static void requireServerThread(ServerLevel level)throws IOException{
  if(level.dimension()!=Level.OVERWORLD||!level.getServer().isSameThread()
     ||level.getMinBuildHeight()!=-64||level.getMaxBuildHeight()!=320)
   throw new IOException("authority requires actual 1.21.1 Overworld server thread");
 }
 private static UUID identity(Path dir,boolean existing)throws IOException{return identity(dir,existing,null);}
 private static UUID identity(Path dir,boolean existing,UUID requested)throws IOException{
  Path marker=dir.resolve("authority-world-id");
  if(Files.exists(marker)){
   try{return UUID.fromString(Files.readString(marker).strip());}
   catch(IllegalArgumentException e){throw new IOException("invalid persistent Cycle world identity",e);}
  }
  if(existing)throw new IOException("missing persistent world identity for existing registry");
  UUID id=requested==null?UUID.randomUUID():requested;Path temp=Files.createTempFile(dir,"authority-world-id-",".tmp");
  try{
   Files.writeString(temp,id+"\n");try(var ch=FileChannel.open(temp,StandardOpenOption.WRITE)){ch.force(true);}
   Files.move(temp,marker,StandardCopyOption.ATOMIC_MOVE);
   try(var ch=FileChannel.open(dir,StandardOpenOption.READ)){ch.force(true);}
   return id;
  }finally{Files.deleteIfExists(temp);}
 }
 static synchronized void loadExisting(ServerLevel level)throws IOException{
  requireServerThread(level);
  if(failed)throw new IOException("Cycle authority unavailable; restart after repair");
  if(binding!=null){
   if(binding.server()!=level.getServer()||(binding.world()!=null&&binding.world()!=level)||binding.store().snapshot().identity().seed()!=level.getSeed())
    throw new IOException("Cycle authority already bound to another world");
   if(binding.world()==null)binding=new Binding(binding.server(),level,binding.store());
   return;
  }
  Path dir=data(level),file=dir.resolve("protected-chunks.bin");
  if(!Files.exists(file)) {
   // Existing identity means an initialized registry may have vanished.
   if(Files.exists(dir.resolve("authority-world-id")))throw new IOException("missing Cycle protection registry");
   return;
  }
  try{
   UUID actual=identity(dir,true);Identity recorded=ProtectionRegistryStore.persistedIdentity(file);
   if(!recorded.worldUid().equals(actual)||recorded.seed()!=level.getSeed())
    throw new IOException("Cycle protection registry belongs to another world");
   binding=new Binding(level.getServer(),level,ProtectionRegistryStore.open(file,recorded));
  }catch(IOException|RuntimeException e){failed=true;throw e;}
 }
 static int configuredPadding(Path config)throws IOException{
  Properties props=new Properties();if(Files.exists(config))try(var in=Files.newInputStream(config)){props.load(in);}
  int blocks=Integer.parseInt(props.getProperty("wwlProtectionExteriorBlocks","128").trim());
  if(blocks<100||blocks>1024)throw new IOException("wwlProtectionExteriorBlocks must be 100..1024");
  return blocks;
 }
 static SortedSet<Chunk> envelope(int[] b,int paddingBlocks)throws IOException{
  if(b.length!=4||b[0]>b[1]||b[2]>b[3]||paddingBlocks<100||paddingBlocks>1024)
   throw new IOException("invalid actual planned chunk envelope/padding");
  int p=(paddingBlocks+15)/16;
  long x=(long)b[0]-p,X=(long)b[1]+p,z=(long)b[2]-p,Z=(long)b[3]+p;
  if(x<-1_875_000||X>1_875_000||z<-1_875_000||Z>1_875_000||
        (X-x+1)*(Z-z+1)>1_000_000)throw new IOException("proposed region exceeds world or registry limit");
  var out=new TreeSet<Chunk>();for(int a=(int)x;a<=X;a++)for(int c=(int)z;c<=Z;c++)out.add(new Chunk(a,c));return out;
 }
 private static Path requireStartup(MinecraftServer server,String rules)throws IOException{
  if(!server.isSameThread()||rules==null||!rules.matches("[0-9a-f]{64}"))
   throw new IOException("actual WWL rules and server startup thread required");
  var dim=server.registryAccess().registryOrThrow(Registries.LEVEL_STEM).getOrThrow(LevelStem.OVERWORLD).type().value();
  if(dim.minY()!=-64||dim.height()!=384)throw new IOException("unqualified Overworld build height");
  Path root=server.getWorldPath(LevelResource.ROOT);
  Settings settings=Settings.read(root.resolve("worldcycle.properties"));
  if(!settings.enabled()||settings.mode()==CycleMode.AMNESIAC)throw new IOException("persistent Cycle disabled");
  requireHealthy();return root;
 }
 static int startupPadding(MinecraftServer server,String activeRules)throws IOException{return configuredPadding(requireStartup(server,activeRules).resolve("worldcycle.properties"));}
 static synchronized Snapshot proposeStartup(MinecraftServer server,String activeRules,int[] actualGeometryBounds)throws IOException{
  Path root=requireStartup(server,activeRules),dir=root.resolve("worldcycle"),file=dir.resolve("protected-chunks.bin");
  if(!configuredRegions(root.resolve("worldcycle.properties")).isEmpty())
   throw new IOException("explicit region override cannot be combined with automatic starting-city envelope");
  int padding=configuredPadding(root.resolve("worldcycle.properties"));
  long seed=server.getWorldData().worldGenOptions().seed();
  Snapshot before=null;
  if(binding!=null){
   if(binding.server()!=server)throw new IOException("wrong Cycle server");
   before=binding.store().snapshot();
  }else if(Files.exists(file)){
   UUID uid=identity(dir,true);Identity id=new Identity(uid,seed,"minecraft:overworld",activeRules,-64,319);
   binding=new Binding(server,null,ProtectionRegistryStore.open(file,id));before=binding.store().snapshot();
  }else if(Files.exists(dir.resolve("authority-world-id")))throw new IOException("missing persisted Cycle registry");
  Identity id=before==null?new Identity(pending!=null&&pending.server()==server?pending.snapshot().identity().worldUid():UUID.randomUUID(),seed,"minecraft:overworld",activeRules,-64,319):before.identity();
  if(id.seed()!=seed||!id.rulesSha256().equals(activeRules))throw new IOException("Cycle proposal identity/rules mismatch");
  var union=new TreeSet<>(envelope(actualGeometryBounds,padding));
  long base=before==null?0:before.revision();
  if(before!=null)union.addAll(before.protectedChunks());
  if(union.size()>1_000_000)throw new IOException("proposed permanent region too large");
  long rev=before!=null&&union.equals(before.protectedChunks())?base:Math.addExact(base,1);
  Snapshot candidate=new Snapshot(id,rev,union);
  pending=new Proposal(server,candidate,padding,base);
  return candidate;
 }
 static Snapshot adoptStartup(MinecraftServer server,String rules,String proposalDigest)throws IOException{
  var lock=publication.writeLock();if(!lock.tryLock())throw new IOException("Cycle publication busy");
  boolean persistenceAttempted=false;
  try{
   synchronized(CycleProtectionRuntime.class){
    Path root=requireStartup(server,rules),dir=root.resolve("worldcycle"),file=dir.resolve("protected-chunks.bin");
    Proposal p=pending;
    if(p==null||p.server()!=server||!p.snapshot().identity().rulesSha256().equals(rules)||
       !p.snapshot().revisionSha256().equals(proposalDigest)||
       p.paddingBlocks()!=configuredPadding(root.resolve("worldcycle.properties")))
      throw new IOException("no matching current Cycle proposal; replan");
    if(!configuredRegions(root.resolve("worldcycle.properties")).isEmpty())
      throw new IOException("Cycle explicit region policy appeared during planning");
    if(binding==null){
     if(p.baseRevision()!=0||Files.exists(file)||Files.exists(dir.resolve("authority-world-id")))
      throw new IOException("Cycle ownership changed before adoption");
     persistenceAttempted=true;Files.createDirectories(dir);
     UUID uid=identity(dir,false,p.snapshot().identity().worldUid());
     if(!uid.equals(p.snapshot().identity().worldUid()))throw new IOException("Cycle UID changed during proposal");
     binding=new Binding(server,null,ProtectionRegistryStore.open(file,p.snapshot().identity()));
    }
    Snapshot before=binding.store().snapshot();
    if(before.revision()!=p.baseRevision()||!before.identity().equals(p.snapshot().identity())||
       !p.snapshot().protectedChunks().containsAll(before.protectedChunks()))throw new IOException("Cycle protection changed before adoption");
    persistenceAttempted=true;Snapshot adopted=binding.store().extend(p.snapshot().protectedChunks());
    if(!adopted.revisionSha256().equals(proposalDigest))throw new IOException("adopted Cycle mask differs from proposal");
    pending=null;return adopted;
   }
  }catch(IOException|RuntimeException e){if(persistenceAttempted)failed=true;throw e;}finally{lock.unlock();}
 }

 static Snapshot reserveStartup(MinecraftServer server,String activeRules)throws IOException{
  if(!server.isSameThread()||activeRules==null||!activeRules.matches("[0-9a-f]{64}"))
   throw new IOException("actual WWL rules and server startup thread required");
  var dimension=server.registryAccess().registryOrThrow(Registries.LEVEL_STEM).getOrThrow(LevelStem.OVERWORLD).type().value();
  if(dimension.minY()!=-64||dimension.height()!=384)throw new IOException("unqualified Overworld build height");
  Path root=server.getWorldPath(LevelResource.ROOT),dir=root.resolve("worldcycle"),file=dir.resolve("protected-chunks.bin");
  Settings settings=Settings.read(root.resolve("worldcycle.properties"));
  if(!settings.enabled()||settings.mode()==CycleMode.AMNESIAC)throw new IOException("persistent Cycle disabled");
  var lock=publication.writeLock();
  if(!lock.tryLock())throw new IOException("Cycle protection publication busy");
  try{
   synchronized(CycleProtectionRuntime.class){
    requireHealthy();
    long seed=server.getWorldData().worldGenOptions().seed();
    var additions=configuredRegions(root.resolve("worldcycle.properties"));
    if(binding==null){
     boolean existing=Files.exists(file);
     if(!existing&&additions.isEmpty())throw new IOException("no explicit Cycle whole-chunk region configured");
     if(!existing&&Files.exists(dir.resolve("authority-world-id")))throw new IOException("missing persisted Cycle registry");
     Files.createDirectories(dir);UUID uid=identity(dir,existing);
     Identity id=new Identity(uid,seed,"minecraft:overworld",activeRules,-64,319);
     binding=new Binding(server,null,ProtectionRegistryStore.open(file,id));
    }
    if(binding.server()!=server||binding.store().snapshot().identity().seed()!=seed||
       !binding.store().snapshot().identity().rulesSha256().equals(activeRules))
      throw new IOException("Cycle startup identity or actual rules mismatch");
    return binding.store().extend(additions);
   }
  }catch(IOException|RuntimeException e){failed=true;throw e;}finally{lock.unlock();}
 }
 // The configured extent belongs to Cycle, not the city/trail planner.
 // Rectangles are inclusive ChunkPos ranges and combined as exact union.
 static Set<Chunk> configuredRegions(Path configuration)throws IOException{
  Properties props=new Properties();if(Files.exists(configuration))try(var in=Files.newInputStream(configuration)){props.load(in);}
  var all=new TreeSet<Chunk>();
  for(String key:props.stringPropertyNames()){
   if(!key.startsWith("wwlProtectedRegion."))continue;
   if(!key.substring("wwlProtectedRegion.".length()).matches("[a-z0-9_-]{1,48}"))throw new IOException("invalid permanent region name");
   String[] values=props.getProperty(key).trim().split("\\s*,\\s*");
   if(values.length!=4)throw new IOException("expected cx1,cz1,cx2,cz2");
   int[] v=Arrays.stream(values).mapToInt(Integer::parseInt).toArray();
   int x=Math.min(v[0],v[2]),X=Math.max(v[0],v[2]),z=Math.min(v[1],v[3]),Z=Math.max(v[1],v[3]);
   new Chunk(x,z);new Chunk(X,Z);
   if((X-(long)x+1)*(Z-(long)z+1)>1_000_000)throw new IOException("permanent region too large");
   for(int a=x;a<=X;a++)for(int b=z;b<=Z;b++){
    all.add(new Chunk(a,b));if(all.size()>1_000_000)throw new IOException("permanent union too large");
   }
  }
  return all;
 }

 static Snapshot reserve(ServerLevel level,String activeRules,Collection<Chunk> additions)throws IOException{
  // Never block the server thread waiting for generation workers (they may
  // need server-thread work). Extension retries at an ordinary safe tick.
  var lock=publication.writeLock();
  if(!lock.tryLock())throw new IOException("Cycle protection publication busy; retry before authoring");
  try{return reserveLocked(level,activeRules,additions);}finally{lock.unlock();}
 }
 private static synchronized Snapshot reserveLocked(ServerLevel level,String activeRules,Collection<Chunk> additions)throws IOException{
  requireServerThread(level);
  if(activeRules==null||!activeRules.matches("[0-9a-f]{64}"))throw new IOException("actual WWL rules SHA required");
  Settings settings=Settings.read(level.getServer().getWorldPath(LevelResource.ROOT).resolve("worldcycle.properties"));
  if(!settings.enabled()||settings.mode()==CycleMode.AMNESIAC)throw new IOException("persistent Cycle protection is not enabled for this Overworld");
  loadExisting(level);
  try{
   if(binding==null){
    Path dir=data(level);Files.createDirectories(dir);UUID uid=identity(dir,false);
    Identity id=new Identity(uid,level.getSeed(),"minecraft:overworld",activeRules,-64,319);
    binding=new Binding(level.getServer(),level,ProtectionRegistryStore.open(dir.resolve("protected-chunks.bin"),id));
   }
   if(!binding.store().snapshot().identity().rulesSha256().equals(activeRules))
    throw new IOException("WWL rules changed; explicit protection migration required");
   return binding.store().extend(additions);
  }catch(IOException|RuntimeException e){failed=true;throw e;}
 }
 static WorldCycle.ProtectionLease acquire(ServerLevel level,String activeRules)throws IOException{
  var lock=publication.readLock();
  if(!lock.tryLock())throw new IOException("Cycle authority extension busy");
  try{
   Binding b=binding;
   if(failed||b==null||b.server()!=level.getServer()||(b.world()!=null&&b.world()!=level)||level.dimension()!=Level.OVERWORLD||level.getSeed()!=b.store().snapshot().identity().seed())
    throw new IOException("no matching active Cycle protection world");
   var s=b.store().snapshot();
   if(!s.identity().rulesSha256().equals(activeRules))throw new IOException("active WWL rules mismatch");
   return new WorldCycle.ProtectionLease(s.exportRuntimeJson(),lock);
  }catch(IOException|RuntimeException e){lock.unlock();throw e;}
 }
 static Snapshot snapshot(ServerLevel level,String activeRules)throws IOException{
  requireServerThread(level);Binding b=binding;
  if(failed||b==null||b.server()!=level.getServer()||(b.world()!=null&&b.world()!=level))throw new IOException("no active persistent Cycle authority");
  var s=b.store().snapshot();
  if(!s.identity().rulesSha256().equals(activeRules))throw new IOException("active WWL rules mismatch");
  return s;
 }
 static void requireHealthy() throws IOException { if(failed)throw new IOException("Cycle protection registry unavailable; do not discard journal or write terrain"); }
 static boolean protectedChunk(ServerLevel level,long key){
  if(failed)return true;Binding b=binding;
  if(b==null||b.server()!=level.getServer()||(b.world()!=null&&b.world()!=level))return false;
  ChunkPos p=new ChunkPos(key);
  try{return b.store().snapshot().isProtectedChunk(p.x,p.z);}
  catch(IllegalStateException e){failed=true;return true;}
 }
 static void close(MinecraftServer server)throws IOException{
  var lock=publication.writeLock();
  if(!lock.tryLock())throw new IOException("Cycle protection still leased by generation worker; close after workers stop");
  try{closeLocked(server);}finally{lock.unlock();}
 }
 private static synchronized void closeLocked(MinecraftServer server)throws IOException{
  if(pending!=null&&pending.server()==server)pending=null;
  if(binding!=null&&binding.server()==server){
   try{binding.store().close();}finally{binding=null;failed=false;}
  }else if(binding==null)failed=false;
 }
}
