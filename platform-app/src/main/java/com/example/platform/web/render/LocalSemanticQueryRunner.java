package com.example.platform.web.render;

import com.example.platform.workflow.run.RunJson;
import java.io.IOException;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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
        String scope=RunJson.digest(tenant+"\n"+project);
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
            Map<String,Object> decoded=RunJson.MAPPER.readValue(originalGrant,Map.class);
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

        Path temporary=null;Process process=null;String phase="BIND";
        try {
            var binding=bind(grantValue,originalGrant);
            makePrivateCache(binding.cache());
            phase="PRIVATE_WORKER_GRANT";
            temporary=Files.createTempDirectory(scratch,"semantic-query-",
                    PosixFilePermissions.asFileAttribute(PRIVATE_DIRECTORY));
            Path workerGrant=temporary.resolve("grant.json");
            Files.createFile(workerGrant,PosixFilePermissions.asFileAttribute(PRIVATE_FILE));
            Files.writeString(workerGrant,RunJson.write(binding.workerGrant()),StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.WRITE);

            phase="CHILD_COMMAND";
            var command=command(grant,workerGrant,binding);
            var builder=new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
            var environment=builder.environment();
            environment.clear();
            environment.put("PATH","/usr/bin:/bin");
            environment.put("LANG","C.UTF-8");
            environment.put("HOME","/tmp");
            environment.put("PYTHONNOUSERSITE","1");
            environment.put("PYTHONDONTWRITEBYTECODE","1");
            environment.put("HF_HUB_OFFLINE","1");
            environment.put("TRANSFORMERS_OFFLINE","1");
            environment.put("CUDA_VISIBLE_DEVICES","");
            phase="PROCESS_START";
            process=builder.start();
            var running=process;
            var output=CompletableFuture.supplyAsync(()->{
                try (var stream=running.getInputStream(); var captured=new java.io.ByteArrayOutputStream()) {
                    byte[] buffer=new byte[8192]; int count; boolean overflow=false;
                    while ((count=stream.read(buffer))!=-1) {
                        int remaining=2_000_001-captured.size();
                        if (remaining>0) captured.write(buffer,0,Math.min(count,remaining));
                        if (count>remaining) overflow=true;
                    }
                    if (overflow) captured.write(0);
                    return captured.toByteArray();
                } catch(IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            byte[] request=RunJson.write(Map.of("tenant",tenant,"project",project,"query",query.strip(),"cachedOnly",cachedOnly))
                    .getBytes(StandardCharsets.UTF_8);
            try(var stdin=process.getOutputStream()) { stdin.write(request); }
            phase="QUERY_WAIT";
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(120);
            while(!process.waitFor(200,TimeUnit.MILLISECONDS)) {
                if(!sameBytes(grant,originalGrant)) {
                    process.destroy();
                    if(!process.waitFor(2,TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                        process.waitFor(2,TimeUnit.SECONDS);
                    }
                    return unauthorized();
                }
                if(System.nanoTime()>=deadline) {
                    process.destroyForcibly();
                    process.waitFor(2,TimeUnit.SECONDS);
                    return SemanticSourceSearch.DynamicResult.failed("QUERY_TIMEOUT");
                }
            }
            phase="OUTPUT_READ";
            byte[] outputBytes=output.get(5,TimeUnit.SECONDS);
            if(!sameBytes(grant,originalGrant))return unauthorized();
            if(outputBytes.length>2_000_000)return SemanticSourceSearch.DynamicResult.failed("QUERY_FAILED");
            phase="RESULT_PARSE";
            var result=RunJson.read(new String(outputBytes,StandardCharsets.UTF_8).trim(),SemanticSourceSearch.DynamicResult.class);
            if(process.exitValue()!=0&&"ANALYSIS_FAILED".equals(result.availability())) {
                String code=result.error()!=null&&result.error().matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                        ?result.error():"UNKNOWN";
                LOGGER.warn("Local semantic query worker failed with {}",code);
            }
            return process.exitValue()!=0&&!"ANALYSIS_FAILED".equals(result.availability())
                    ?SemanticSourceSearch.DynamicResult.failed("QUERY_FAILED"):result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if(process!=null)process.destroyForcibly();
            return SemanticSourceSearch.DynamicResult.failed("QUERY_INTERRUPTED");
        } catch (IOException|java.util.concurrent.ExecutionException|java.util.concurrent.TimeoutException|RuntimeException invalid) {
            LOGGER.warn("Local semantic query could not complete during {} ({})",phase,invalid.getClass().getSimpleName());
            if(process!=null)process.destroyForcibly();
            return SemanticSourceSearch.DynamicResult.failed("QUERY_UNAVAILABLE");
        } finally {
            if(process!=null&&process.isAlive())process.destroyForcibly();
            if(temporary!=null) {
                try { Files.deleteIfExists(temporary.resolve("grant.json")); Files.deleteIfExists(temporary); }
                catch(IOException ignored) { /* The private scratch is retained for operator inspection. */ }
            }
        }
    }

    private List<String> command(Path liveGrant,Path workerGrant,Binding binding) throws IOException {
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
                "--ro-bind",workerGrant.toString(),GRANT_TARGET,"--ro-bind",liveGrant.toString(),LIVE_GRANT_TARGET,
                "--bind",binding.cache().toString(),CACHE_TARGET,"--dir","/data","--dir",INDEX_DIRECTORY,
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
            Files.createFile(cache);
            Files.setPosixFilePermissions(cache,PRIVATE_FILE);
        } else if(!privateFile(cache))throw new IOException("Semantic query cache unavailable");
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
