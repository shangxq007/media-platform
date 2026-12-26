package com.example.platform.creative;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.example.platform.sandbox.BubblewrapSandboxCapabilityDetector;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Offline prompt encoding in a networkless, read-only local inference sandbox. */
@Component
public class LocalSemanticQueryRunner {
    private static final org.slf4j.Logger LOGGER=org.slf4j.LoggerFactory.getLogger(LocalSemanticQueryRunner.class);
    private static final Set<PosixFilePermission> PRIVATE_FILE=Set.of(
            PosixFilePermission.OWNER_READ,PosixFilePermission.OWNER_WRITE);
    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY=Set.of(
            PosixFilePermission.OWNER_READ,PosixFilePermission.OWNER_WRITE,PosixFilePermission.OWNER_EXECUTE);
    private static final String GRANT_TARGET="/worker/grant.json";
    private static final String LIVE_GRANT_TARGET="/worker/live-grant.json";
    private static final String CACHE_TARGET="/worker/query-cache.json";
    private static final String INDEX_DIRECTORY="/data/index";
    private static final String MODEL_DIRECTORY="/data/text-model";
    private final Path script;
    private final Path grants;
    private final Path scratch;
    private final Path sandbox;
    private final Path python;

    public LocalSemanticQueryRunner(@Value("${platform.source-search.query-script:}") String script,
                                    @Value("${platform.source-search.query-grant-directory:}") String grants,
                                    @Value("${platform.source-search.query-python:}") String python,
                                    @Value("${platform.source-search.query-sandbox:/usr/bin/bwrap}") String sandbox,
                                    @Value("${platform.source-search.query-scratch:}") String scratch) {
        this.script=blank(script)?null:Path.of(script).toAbsolutePath().normalize();
        this.grants=blank(grants)?null:Path.of(grants).toAbsolutePath().normalize();
        this.python=blank(python)?null:Path.of(python).toAbsolutePath().normalize();
        this.sandbox=blank(sandbox)?null:Path.of(sandbox).toAbsolutePath().normalize();
        this.scratch=blank(scratch)?Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize():Path.of(scratch).toAbsolutePath().normalize();
    }

    public SemanticSourceSearch.DynamicResult query(String tenant,String project,String query) {
        return query(tenant,project,query,false);
    }

    /** Read a completed result from the durable query cache without permitting new model work. */
    public SemanticSourceSearch.DynamicResult cachedQuery(String tenant,String project,String query) {
        return query(tenant,project,query,true);
    }

    private SemanticSourceSearch.DynamicResult query(String tenant,String project,String query,boolean cachedOnly) {
        if(grants==null)return SemanticSourceSearch.DynamicResult.unavailable();
        String scope=ReviewedContent.digest(tenant+"\n"+project);
        Path grant=grants.resolve(scope+".json");
        if (Files.isSymbolicLink(grant)||!Files.isRegularFile(grant,LinkOption.NOFOLLOW_LINKS)
                ||!Files.isDirectory(grants,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(grants))
            return SemanticSourceSearch.DynamicResult.unavailable();
        if (!queryFilePrivate(grant)) return SemanticSourceSearch.DynamicResult.unavailable();

        byte[] originalGrant;
        Map<String,Object> grantValue;
        try {
            originalGrant=Files.readAllBytes(grant);
            if(originalGrant.length>8_000_000)return SemanticSourceSearch.DynamicResult.failed("GRANT_INVALID");
            @SuppressWarnings("unchecked")
            Map<String,Object> decoded=ReviewedContent.reader(Map.class).readValue(originalGrant);
            grantValue=decoded;
        } catch(IOException|RuntimeException invalid) {
            return SemanticSourceSearch.DynamicResult.failed("GRANT_INVALID");
        }
        if(!Boolean.TRUE.equals(grantValue.get("enabled"))
                ||!tenant.equals(grantValue.get("tenant"))||!project.equals(grantValue.get("project"))
                ||!grantCurrent(grantValue))
            return unauthorized();
        Object authorized=grantValue.get("queries");
        if(!(authorized instanceof List<?> queries)||query==null||query.isBlank()||query.length()>300
                ||!queries.contains(query.strip())) return unauthorized();
        if(script==null||python==null||sandbox==null||Files.isSymbolicLink(script)
                ||!Files.isRegularFile(script,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(sandbox)
                ||!Files.isRegularFile(sandbox,LinkOption.NOFOLLOW_LINKS)||!Files.isExecutable(sandbox)
                ||!Files.isDirectory(scratch,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(scratch))
            return SemanticSourceSearch.DynamicResult.unavailable();

        Path temporary=null;String phase="BIND";
        try {
            var binding=bind(grantValue,originalGrant);
            if (!cachedOnly) makePrivateCache(binding.cache());
            var mount = cacheMount(binding.cache(), cachedOnly);
            if (mount.present()) binding.workerGrant().put("cacheIdentity", mount.identity());
            var modelKey = Files.getAttribute(binding.model(), "basic:fileKey", LinkOption.NOFOLLOW_LINKS);
            phase="PRIVATE_WORKER_GRANT";
            temporary=Files.createTempDirectory(scratch,"semantic-query-",
                    PosixFilePermissions.asFileAttribute(PRIVATE_DIRECTORY));
            Path workerGrant=temporary.resolve("grant.json");
            Files.createFile(workerGrant,PosixFilePermissions.asFileAttribute(PRIVATE_FILE));
            var requestWriter = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writer().with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
            Files.writeString(workerGrant,requestWriter.writeValueAsString(binding.workerGrant()),StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.WRITE);

            Path input=Files.createFile(temporary.resolve("request.json"),PosixFilePermissions.asFileAttribute(PRIVATE_FILE));
            Files.writeString(input,requestWriter.writeValueAsString(Map.of("tenant",tenant,"project",project,"query",query.strip(),"cachedOnly",cachedOnly)));
            phase="CHILD_COMMAND";
            var launcher=BubblewrapSandboxCapabilityDetector.detect(sandbox).launcher();
            if (launcher.isEmpty()) return SemanticSourceSearch.DynamicResult.failed("SANDBOX_UNAVAILABLE");
            var result=launcher.get().launchPreparedCommand(command(grant,workerGrant,binding,mount),temporary,
                    Duration.ofSeconds(120),2_000_000,()->!sameBytes(grant,originalGrant)||!grantCurrent(grantValue));
            if (!sameBytes(grant,originalGrant) || !grantCurrent(grantValue)) return unauthorized();
            if (result.failure().isPresent() || result.stdout().truncated() || result.exitCode().orElse(-1)!=0)
                return SemanticSourceSearch.DynamicResult.failed("QUERY_FAILED");
            // A completed child cannot authorize a replaced cache, model root or index.
            if (!mount.equals(cacheMount(binding.cache(), cachedOnly))
                    || !modelKey.equals(Files.getAttribute(binding.model(), "basic:fileKey", LinkOption.NOFOLLOW_LINKS))
                    || !privateFile(binding.index()) || Files.size(binding.index()) > 8_000_000
                    || !binding.index().getFileName().toString().equals(scope+"."+hex(sha256(Files.readAllBytes(binding.index())))+".json"))
                return SemanticSourceSearch.DynamicResult.failed("QUERY_UNAVAILABLE");
            if (!sameBytes(grant,originalGrant) || !grantCurrent(grantValue)) return unauthorized();
            phase="RESULT_PARSE";
            return ReviewedContent.reader(SemanticSourceSearch.DynamicResult.class).readValue(result.stdout().utf8().trim());
        } catch (IOException|RuntimeException invalid) {
            LOGGER.warn("Local semantic query could not complete during {} ({})",phase,invalid.getClass().getSimpleName());
            return SemanticSourceSearch.DynamicResult.failed("QUERY_UNAVAILABLE");
        } finally {
            if(temporary!=null) {
                try { Files.deleteIfExists(temporary.resolve("request.json")); Files.deleteIfExists(temporary.resolve("grant.json")); Files.deleteIfExists(temporary); }
                catch(IOException ignored) { /* The private scratch is retained for operator inspection. */ }
            }
        }
    }

    private List<String> command(Path liveGrant,Path workerGrant,Binding binding,CacheMount mount) throws IOException {
        var args=new ArrayList<String>();
        args.add(sandbox.toString());
        args.addAll(List.of("--unshare-all","--die-with-parent","--new-session","--ro-bind","/usr","/usr",
                "--symlink","usr/bin","/bin","--symlink","usr/sbin","/sbin",
                "--symlink","usr/lib","/lib","--symlink","usr/lib64","/lib64",
                "--proc","/proc","--dev","/dev","--tmpfs","/tmp","--dir","/etc"));
        bindIfPresent(args,Path.of("/etc/ld.so.cache"));
        Path encoder=script.resolveSibling("local_clip_encoder.py");
        if(Files.isSymbolicLink(encoder)||!Files.isRegularFile(encoder,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Pinned local embedding implementation is unavailable");
        args.addAll(List.of("--dir","/worker","--ro-bind",script.toString(),"/worker/query_semantic_index.py",
                "--ro-bind",encoder.toString(),"/worker/local_clip_encoder.py",
                "--ro-bind",workerGrant.resolveSibling("request.json").toString(),"/worker/request.json",
                "--ro-bind",workerGrant.toString(),GRANT_TARGET,"--ro-bind",liveGrant.toString(),LIVE_GRANT_TARGET));
        if (mount.present()) args.addAll(List.of(mount.flag(), binding.cache().toString(), CACHE_TARGET));
        args.addAll(List.of("--dir","/data","--dir",INDEX_DIRECTORY,
                "--ro-bind",binding.index().toString(),INDEX_DIRECTORY+"/"+binding.index().getFileName(),
                "--dir",MODEL_DIRECTORY,"--ro-bind",binding.model().toString(),MODEL_DIRECTORY,
                "--dir","/opt","--dir","/opt/query-python","--ro-bind",python.getParent().getParent().toString(),"/opt/query-python",
                "--chdir","/tmp","--setenv","PATH","/opt/query-python/bin:/usr/bin:/bin",
                "--setenv","LANG","C.UTF-8","--setenv","HOME","/tmp","--setenv","PYTHONNOUSERSITE","1",
                "--setenv","PYTHONDONTWRITEBYTECODE","1","--setenv","HF_HUB_OFFLINE","1",
                "--setenv","TRANSFORMERS_OFFLINE","1","--setenv","CUDA_VISIBLE_DEVICES","",
                "--setenv","OMP_NUM_THREADS","2","--setenv","MKL_NUM_THREADS","2",
                "--setenv","OPENBLAS_NUM_THREADS","1","--setenv","TOKENIZERS_PARALLELISM","false"));
        bindInterpreterRuntime(args,python);
        args.add("--");
        args.add("/opt/query-python/bin/python");
        args.add("/worker/query_semantic_index.py");
        args.add("--request-file");args.add("/worker/request.json");
        args.add("--grant");args.add(GRANT_TARGET);
        args.add("--live-grant");args.add(LIVE_GRANT_TARGET);
        args.add("--grant-sha256");args.add(hex(sha256(binding.originalGrant())));
        return List.copyOf(args);
    }

    static void bindInterpreterRuntime(List<String> args,Path configuredPython) throws IOException {
        Path executable=configuredPython.toAbsolutePath().normalize();
        var absoluteTargets=new ArrayList<Path>();
        for(int depth=0;depth<16&&Files.isSymbolicLink(executable);depth++) {
            Path target=Files.readSymbolicLink(executable);
            executable=target.isAbsolute()?target.normalize():executable.getParent().resolve(target).normalize();
            if(target.isAbsolute())absoluteTargets.add(executable);
        }
        if(Files.isSymbolicLink(executable)||!Files.isRegularFile(executable,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Query interpreter runtime is unavailable");
        executable=executable.toRealPath();
        Path destination=executable.getParent()==null?null:executable.getParent().getParent();
        if(destination==null)
            throw new IOException("Query interpreter runtime is unavailable");
        Path source=destination.toRealPath();
        if(!Files.isDirectory(source,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(source))
            throw new IOException("Query interpreter runtime is unavailable");
        var directories=new java.util.HashSet<Path>();
        directories.add(Path.of("/"));
        for(int index=0;index+1<args.size();index++)
            if(args.get(index).equals("--dir"))directories.add(Path.of(args.get(index+1)));
        boolean systemRuntime=source.equals(Path.of("/usr"))||source.startsWith(Path.of("/usr"));
        if(!systemRuntime) {
            addDirectoryTree(args,directories,destination);
            args.addAll(List.of("--ro-bind",source.toString(),destination.toString()));
        }

        Path executableSuffix=source.relativize(executable);
        for(Path alias: absoluteTargets) {
            if(!Files.exists(alias)||!alias.toRealPath().equals(executable))continue;
            Path aliasRoot=alias;
            for(Path ignored:executableSuffix)aliasRoot=aliasRoot.getParent();
            if(aliasRoot==null||aliasRoot.equals(source)||!aliasRoot.resolve(executableSuffix).normalize().equals(alias))continue;
            if(systemRuntime&&aliasRoot.startsWith(Path.of("/usr")))continue;
            if(directories.contains(aliasRoot))
                throw new IOException("Query interpreter alias path conflicts with a sandbox directory");
            // Preserve an absolute venv interpreter link while binding only its exact immutable runtime.
            addDirectoryTree(args,directories,aliasRoot.getParent());
            args.addAll(List.of("--symlink",source.toString(),aliasRoot.toString()));
        }
    }

    private static void addDirectoryTree(List<String> args,Set<Path> directories,Path destination) {
        var parents=new ArrayList<Path>();
        for(Path current=destination;current!=null&&!current.equals(Path.of("/"));current=current.getParent())
            parents.add(current);
        java.util.Collections.reverse(parents);
        for(Path parent:parents)if(directories.add(parent))args.addAll(List.of("--dir",parent.toString()));
    }

    private static void bindIfPresent(List<String> args,Path source) {
        if(Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS))
            args.addAll(List.of("--ro-bind",source.toString(),source.toString()));
    }

    @SuppressWarnings("unchecked")
    private static Binding bind(Map<String,Object> fullGrant,byte[] originalGrant) throws IOException {
        var models=(Map<String,Object>)fullGrant.get("models");
        var text=(Map<String,Object>)models.get("text");
        Path model=absolutePath(text.get("directory"),"text model directory");
        if(Files.isSymbolicLink(model)||!Files.isDirectory(model,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Text model directory unavailable");
        try(var files=Files.walk(model)) {
            if(files.anyMatch(Files::isSymbolicLink))
                throw new IOException("Pinned text model must be a materialized read-only directory");
        }
        Path index=absolutePath(fullGrant.get("indexFile"),"semantic index");
        if(Files.isSymbolicLink(index)||!Files.isRegularFile(index,LinkOption.NOFOLLOW_LINKS)||!privateFile(index))
            throw new IOException("Semantic index unavailable");
        Path cache=absolutePath(fullGrant.get("queryCacheFile"),"semantic query cache");

        var workerGrant=new java.util.LinkedHashMap<String,Object>();
        for(String key:List.of("enabled","tenant","project","expiresAt","queries","previousQueries","maxFrames"))
            if(fullGrant.containsKey(key))workerGrant.put(key,fullGrant.get(key));
        var workerModels=new java.util.LinkedHashMap<String,Object>();
        for(String role:List.of("image","text")) {
            var source=(Map<String,Object>)models.get(role);
            var profile=new java.util.LinkedHashMap<String,Object>(source);
            profile.put("directory",role.equals("text")?MODEL_DIRECTORY:"/model-not-mounted");
            workerModels.put(role,profile);
        }
        workerGrant.put("models",workerModels);
        workerGrant.put("indexFile",INDEX_DIRECTORY+"/"+index.getFileName());
        workerGrant.put("queryCacheFile",CACHE_TARGET);
        return new Binding(index,model,cache,workerGrant,originalGrant);
    }

    private static Path absolutePath(Object raw,String label) throws IOException {
        if(!(raw instanceof String value)||value.isBlank())throw new IOException("Missing "+label);
        Path result=Path.of(value);
        if(!result.isAbsolute()||!result.normalize().equals(result))throw new IOException("Invalid "+label);
        return result;
    }

    // Pin the object before building the command. The worker compares the opened descriptor
    // with this identity before reading. An absent cache has no bind at all.
    record CacheMount(String flag, String identity) {
        boolean present() { return identity != null; }
    }

    static CacheMount cacheMount(Path cache, boolean cachedOnly) throws IOException {
        var parent = cache.getParent();
        if (parent == null) throw new IOException("Missing cache directory");
        var absent = new CacheMount("--ro-bind", null);
        try {
            if (!parent.toRealPath().equals(parent)
                    || !Files.getPosixFilePermissions(parent, LinkOption.NOFOLLOW_LINKS).equals(PRIVATE_DIRECTORY)
                    || !Files.getOwner(parent, LinkOption.NOFOLLOW_LINKS).equals(Files.getOwner(Path.of("/proc/self"))))
                throw new IOException("Invalid cache directory");
            var file = Files.readAttributes(cache, "unix:dev,ino,nlink,uid,mode", LinkOption.NOFOLLOW_LINKS);
            if ((int)file.get("mode") != 0100600 || (int)file.get("nlink") != 1
                    || !file.get("uid").equals(Files.getAttribute(Path.of("/proc/self"), "unix:uid")))
                throw new IOException("Invalid cache file");
            return new CacheMount(cachedOnly ? "--ro-bind" : "--bind", file.get("dev")+":"+Long.toUnsignedString((long)file.get("ino")));
        } catch (java.nio.file.NoSuchFileException missing) {
            if (!cachedOnly) throw missing;
            for (Path part = parent; part != null; part = part.getParent()) {
                if (Files.isSymbolicLink(part)) throw new IOException("Invalid cache path");
            }
            return absent;
        }
    }

    private static void makePrivateCache(Path cache) throws IOException {
        if(Files.isSymbolicLink(cache))throw new IOException("Semantic query cache unavailable");
        Path parent=cache.getParent();
        if(parent==null)throw new IOException("Semantic query cache unavailable");
        if(!Files.exists(parent,LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(parent);
            Files.setPosixFilePermissions(parent,PRIVATE_DIRECTORY);
        } else if(Files.isSymbolicLink(parent)||!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS)
                ||!Files.getPosixFilePermissions(parent,LinkOption.NOFOLLOW_LINKS).equals(PRIVATE_DIRECTORY))
            throw new IOException("Semantic query cache unavailable");
        if(!Files.exists(cache,LinkOption.NOFOLLOW_LINKS)) {
            Files.createFile(cache, PosixFilePermissions.asFileAttribute(PRIVATE_FILE));
        } else if(!privateFile(cache))throw new IOException("Semantic query cache unavailable");
        // The sandbox can only sync the mounted file, never its host directory.
        try (var directory = FileChannel.open(parent);
             var container = FileChannel.open(parent.getParent())) {
            directory.force(true);
            container.force(true);
        }
    }

    private static boolean queryFilePrivate(Path file) {
        try { return privateFile(file); }
        catch(IOException|UnsupportedOperationException invalid) { return false; }
    }
    private static boolean privateFile(Path file) throws IOException {
        return !Files.isSymbolicLink(file)&&Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)
                &&Files.getPosixFilePermissions(file,LinkOption.NOFOLLOW_LINKS).equals(PRIVATE_FILE);
    }
    private static boolean sameBytes(Path file,byte[] expected) {
        try { return !Files.isSymbolicLink(file)&&MessageDigest.isEqual(Files.readAllBytes(file),expected); }
        catch(IOException invalid) { return false; }
    }
    private static byte[] sha256(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch(java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String hex(byte[] value) {
        var result=new StringBuilder(value.length*2);
        for(byte item:value)result.append(String.format("%02x",item));
        return result.toString();
    }
    private static boolean blank(String value) { return value==null||value.isBlank(); }
    private static boolean grantCurrent(Map<String,Object> grant) {
        try {
            Object raw=grant.get("expiresAt");
            return raw instanceof String value && Instant.parse(value).isAfter(Instant.now());
        } catch(RuntimeException invalid) { return false; }
    }
    private static SemanticSourceSearch.DynamicResult unauthorized() {
        return new SemanticSourceSearch.DynamicResult("UNAUTHORIZED_QUERY",null,null,null,null,null,null,false,null,List.of());
    }

    private record Binding(Path index,Path model,Path cache,Map<String,Object> workerGrant,byte[] originalGrant) {}
}
