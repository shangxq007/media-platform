package com.example.platform.runtime;

import com.example.platform.runtime.nodes.WorkerNodeStore;
import org.springframework.context.annotation.Import;

/** Register administration in the API without importing worker dispatch or registration loops. */
@Import(WorkerNodeStore.class)
public class WorkerAdministrationConfiguration {}
