package io.messager.core.domain;

// The durable-job-queue state machine, applied here to outbound message delivery.
// PENDING/RETRY are claimable;
// CLAIMED/RUNNING are held by a worker; DONE/FAILED are normal terminal outcomes; DEAD is a
// manual/ops terminal state once max_attempts is exhausted.
public enum JobStatus { PENDING, CLAIMED, RUNNING, DONE, FAILED, RETRY, DEAD }
