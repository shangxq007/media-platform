package com.example.platform.artifact.contract;

/** Independent ISO/IEC 23091-2 code points. Null records an absent or unspecified declaration. */
public record SourceColorSignal(Integer fullRange,Integer matrix,Integer primaries,Integer transfer) {
    public boolean conflicts(SourceColorSignal other) {
        return other!=null && (different(fullRange,other.fullRange) || different(matrix,other.matrix)
                || different(primaries,other.primaries) || different(transfer,other.transfer));
    }
    private static boolean different(Integer a,Integer b) { return a!=null && b!=null && !a.equals(b); }
}
