package com.example.platform.sandbox.worker.app;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;

/** Private, supervisor-provisioned mount points. Never lease an unverified or dirty slot. */
final class MountedJobOutputs {
    private static final long LIMIT = 2L * 1024 * 1024;
    private record Identity(Object root, Object job, Object output) {}
    private final Map<Path, Identity> mounts = new HashMap<>();
    private final ArrayBlockingQueue<Path> available = new ArrayBlockingQueue<>(2);

    MountedJobOutputs(Path root) throws IOException {
        privateDirectory(root);
        var devices = new HashSet<Object>();
        devices.add(device(root));
        for (int i = 0; i < 2; i++) {
            Path job = root.resolve(Integer.toString(i));
            Identity identity = identity(job);
            Path output = checkEmpty(job);
            if (!device(job).equals(device(root)) || !devices.add(device(output))) {
                throw new IOException("Sandbox output requires a dedicated filesystem per slot");
            }
            mounts.put(job, identity);
            available.add(job);
        }
    }

    private static Object privateDirectory(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class);
        if (!path.equals(path.toRealPath()) || !attrs.isDirectory() || attrs.fileKey() == null
                || !Files.getOwner(path).equals(Files.getOwner(Path.of("/proc/self")))
                || !Files.getPosixFilePermissions(path).equals(PosixFilePermissions.fromString("rwx------"))
                || !Files.isWritable(path) || !Files.isExecutable(path)) {
            throw new IOException("Sandbox slot is not private");
        }
        return attrs.fileKey();
    }

    private static Identity identity(Path job) throws IOException {
        return new Identity(privateDirectory(job.getParent()), privateDirectory(job),
                privateDirectory(job.resolve(".sandbox-output")));
    }

    private static Object device(Path path) throws IOException {
        return Files.getAttribute(path, "unix:dev");
    }

    private static Path checkEmpty(Path job) throws IOException {
        Path output = job.resolve(".sandbox-output");
        FileStore store = Files.getFileStore(output);
        try (var entries = Files.list(job); var files = Files.list(output)) {
            if (!store.type().equals("tmpfs") || store.getTotalSpace() != LIMIT
                    || store.getUsableSpace() != LIMIT || entries.count() != 1 || files.findAny().isPresent()) {
                throw new IOException("Unqualified sandbox output mount");
            }
        }
        return output;
    }

    private final java.util.concurrent.atomic.AtomicInteger healthy = new java.util.concurrent.atomic.AtomicInteger(2);

    boolean healthy() {
        return healthy.get() > 0;
    }

    void quarantine() {
        healthy.decrementAndGet();
    }

    Path acquire() throws IOException {
        Path job = available.poll();
        if (job == null) throw new IOException("No sandbox output slot available");
        try {
            verifyMount(job);
            checkEmpty(job);
            return job;
        } catch (IOException | RuntimeException failure) {
            quarantine();
            throw failure;
        }
    }

    private void verifyMount(Path job) throws IOException {
        if (!identity(job).equals(mounts.get(job))) {
            throw new IOException("Sandbox output mount changed");
        }
    }

    // Call only after the process tree and both capture streams are closed.
    // Do not follow job-created links or delete either mount point. Any failure
    // quarantines this slot until the supervisor replaces the private mounts.
    void release(Path job) throws IOException {
        Path output = job.resolve(".sandbox-output");
        verifyMount(job);
        Files.walkFileTree(job, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                if (!dir.equals(job) && !dir.equals(output)) Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
        checkEmpty(job);
        available.add(job);
    }
}
