package com.example.platform.identity.api.account;

/** Current account, tenant and membership must all be usable. Does not grant access. */
public interface MembershipEligibility {
    boolean isUsableMembership(String id, String tenantId);
}
