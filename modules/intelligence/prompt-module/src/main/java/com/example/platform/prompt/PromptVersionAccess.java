package com.example.platform.prompt;

import com.example.platform.shared.authorization.CanonicalActor;

/** The hosting application resolves an authenticated catalog member and checks edit authority. */
public interface PromptVersionAccess {
    CanonicalActor requireReader();
    CanonicalActor requireEditor(String resource);
}
