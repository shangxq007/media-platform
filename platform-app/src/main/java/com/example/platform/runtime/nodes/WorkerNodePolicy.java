package com.example.platform.runtime.nodes;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Desired scope is persisted separately from an expiring Worker observation. */
public record WorkerNodePolicy(Set<String> enabled, Set<String> devices, int slots, boolean drain,
        Long cpuMillicores, Long memoryBytes, Long scratchBytes) {
    public WorkerNodePolicy {
        enabled = Set.copyOf(Objects.requireNonNull(enabled));
        devices = Set.copyOf(Objects.requireNonNull(devices));
        if (slots < 1 || slots > 4096 || enabled.size() > 512 || devices.size() > 128
                || enabled.stream().anyMatch(s -> s.isBlank() || s.length() > 300)
                || devices.stream().anyMatch(s -> s.isBlank() || s.length() > 128)) {
            throw new IllegalArgumentException("Invalid Worker policy limits");
        }
        for (Long cap : new Long[]{cpuMillicores,memoryBytes,scratchBytes}) {
            if (cap != null && cap < 1) throw new IllegalArgumentException("Resource caps must be positive");
        }
    }

    public record Enrollment(String id, String host, String tenant, String workspace, String label, String preset) {}
    public record Offer(String key, String capability, String version, String implementation, String binding,
            boolean verified, boolean permitted, String reason, long cpu, long memory, long scratch,
            List<String> dependencies) {
        public Offer { dependencies = List.copyOf(dependencies); }
    }
    public record Inventory(List<Offer> offers, List<String> visibleDevices, int slots, boolean drain,
            long cpu, long memory, long scratch, long freeMemory, long freeScratch, String localMode,
            String fallback, String architecture, Integer maxWidth, Integer maxHeight) {
        public Inventory { offers=List.copyOf(offers); visibleDevices=List.copyOf(visibleDevices); }
    }
    public record Reserved(long cpu,long memory,long scratch) {}
    public record Node(Enrollment enrollment, long version, WorkerNodePolicy desired, long acknowledged,
            long generation, String incarnation, String observedAt, boolean online, int running,
            int hostRunning, int hostSlots, Reserved reserved, Inventory inventory) {
        public boolean applied() { return online && acknowledged==version && version>0; }
        public String unavailable(Set<String> required) {
            if (!online || inventory==null) return "OFFLINE";
            if ("PROBE_FAILED".equals(inventory.localMode())) return "PROBE_FAILED";
            if (desired.drain() || inventory.drain()) return "DRAINING";
            if (version==0 || version!=acknowledged) return "PENDING_ACKNOWLEDGEMENT";
            if (required.isEmpty()) return "UNSUPPORTED";
            for (String key : required) {
                var found=inventory.offers().stream().filter(o -> o.key().equals(key)).findFirst();
                if (found.isEmpty() || !found.get().verified()) return "UNSUPPORTED";
                var offer=found.get();
                if (!offer.permitted() || !desired.enabled().contains(key)) return "PROHIBITED";
                if (offer.cpu()>cap(inventory.cpu(),desired.cpuMillicores())
                        || offer.memory()>cap(inventory.memory(),desired.memoryBytes())
                        || offer.scratch()>cap(inventory.scratch(),desired.scratchBytes())) return "RESOURCE_LIMIT";
                if (offer.cpu()>cap(inventory.cpu(),desired.cpuMillicores())-reserved.cpu()
                        || offer.memory()>cap(inventory.memory(),desired.memoryBytes())-reserved.memory()
                        || offer.scratch()>cap(inventory.scratch(),desired.scratchBytes())-reserved.scratch()) return "BUSY";
                if (offer.scratch()>inventory.freeScratch() || offer.memory()>inventory.freeMemory()) return "BUSY";
            }
            if (running>=Math.min(desired.slots(),inventory.slots()) || hostRunning>=hostSlots) return "BUSY";
            return null;
        }
    }
    static long cap(long local,Long desired) { return desired==null?local:Math.min(local,desired); }
}

