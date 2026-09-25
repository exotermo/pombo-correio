package io.messager.core.domain;

// Mirrors the etapa 6.5 execution_jobs state machine (ADR-013 in the Hermes repo), applied
// here to outbound message delivery instead of LLM execution. PENDING/RETRY are claimable;
// CLAIMED/RUNNING are held by a worker; DONE/FAILED are normal terminal outcomes; DEAD is a
// manual/ops terminal state once max_attempts is exhausted.
public enum JobStatus { PENDING, CLAIMED, RUNNING, DONE, FAILED, RETRY, DEAD }
