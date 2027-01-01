package com.example.platform.creative;

import com.example.platform.creative.LocalSemanticQueryRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.creative.ReviewedContent;
import java.util.ArrayList;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalSemanticQueryRunnerScopeTest {
    @TempDir Path directory;

    @Test
    void cachedWorkerNeverCreatesOrReceivesWritableState() throws Exception {
        Path parent = directory.resolve("private");
        Path file = parent.resolve("cache");
        var cold = LocalSemanticQueryRunner.cacheMount(file, true);
        assertTrue(!cold.present() && Files.notExists(parent));
        Files.createDirectory(parent, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        assertEquals(cold, LocalSemanticQueryRunner.cacheMount(file, true));
        Files.createFile(file, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
        var hit = LocalSemanticQueryRunner.cacheMount(file, true);
        assertTrue(hit.present());
        assertEquals("--ro-bind", hit.flag());
        assertEquals("--bind", LocalSemanticQueryRunner.cacheMount(file, false).flag());
        Path old = Files.move(file, parent.resolve("old"));
        Files.createSymbolicLink(file, old);
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> LocalSemanticQueryRunner.cacheMount(file, true));
    }

    @Test
    void unapprovedPromptIsRejectedBeforeCheckingOrStartingTheWorker() throws Exception {
        String tenant="tenant-1",project="project-1";
        Path grant=directory.resolve(ReviewedContent.digest(tenant+"\n"+project)+".json");
        Files.writeString(grant,new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("enabled",true,"tenant",tenant,"project",project,
                "expiresAt","2099-01-01T00:00:00Z","queries",List.of("authorized prompt"))));
        Files.setPosixFilePermissions(grant,Set.of(PosixFilePermission.OWNER_READ,PosixFilePermission.OWNER_WRITE));

        var runner=new LocalSemanticQueryRunner(directory.resolve("missing-script.py").toString(),directory.toString(),
                directory.resolve("missing-python").toString(),directory.resolve("missing-bwrap").toString(),directory.toString());

        assertEquals("UNAUTHORIZED_QUERY",runner.query(tenant,project,"new unapproved prompt").availability());
        assertEquals("UNANALYSED",runner.query(tenant,project,"authorized prompt").availability());
        try(var files=Files.list(directory)) {
            assertEquals(1,files.count());
        }
    }

    @Test
    void expiredProjectGrantIsRejectedBeforeCreatingQueryWorkerState() throws Exception {
        String tenant="tenant-1",project="project-1";
        Path grant=directory.resolve(ReviewedContent.digest(tenant+"\n"+project)+".json");
        Files.writeString(grant,new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("enabled",true,"tenant",tenant,"project",project,
                "expiresAt","2000-01-01T00:00:00Z","queries",List.of("authorized prompt"))));
        Files.setPosixFilePermissions(grant,Set.of(PosixFilePermission.OWNER_READ,PosixFilePermission.OWNER_WRITE));

        var runner=new LocalSemanticQueryRunner(directory.resolve("missing-script.py").toString(),directory.toString(),
                directory.resolve("missing-python").toString(),directory.resolve("missing-bwrap").toString(),directory.toString());
        assertEquals("UNAUTHORIZED_QUERY",runner.query(tenant,project,"authorized prompt").availability());
        try(var files=Files.list(directory)) {
            assertEquals(1,files.count());
        }
    }

    @Test
    void interpreterSandboxRecreatesAbsoluteRuntimeAliasUsedByVirtualEnvironment() throws Exception {
        Path runtime=directory.resolve("cpython-versioned");
        Path executable=runtime.resolve("bin/python3.11");
        Files.createDirectories(executable.getParent());
        Files.writeString(executable,"synthetic interpreter");

        Path alias=directory.resolve("cpython-stable");
        Files.createSymbolicLink(alias,runtime);
        Path virtualEnvironment=directory.resolve("venv");
        Path pythonLink=virtualEnvironment.resolve("bin/python");
        Files.createDirectories(pythonLink.getParent());
        Files.createSymbolicLink(pythonLink.getParent().resolve("python3.11"),alias.resolve("bin/python3.11"));
        Files.createSymbolicLink(pythonLink,Path.of("python3.11"));

        var arguments=new ArrayList<String>();
        LocalSemanticQueryRunner.bindInterpreterRuntime(arguments,pythonLink);

        assertTrue(containsTriple(arguments,"--ro-bind",runtime.toString(),runtime.toString()));
        assertTrue(containsTriple(arguments,"--symlink",runtime.toString(),alias.toString()));
    }

    private static boolean containsTriple(List<String> arguments,String first,String second,String third) {
        for(int index=0;index+2<arguments.size();index++)
            if(arguments.get(index).equals(first)&&arguments.get(index+1).equals(second)
                    &&arguments.get(index+2).equals(third))return true;
        return false;
    }
}
