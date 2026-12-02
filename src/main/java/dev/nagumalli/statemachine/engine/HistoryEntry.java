package dev.nagumalli.statemachine.engine;

import java.time.Instant;

public record HistoryEntry(String fromState, String toState, String event, long version, String actor,
                           String idempotencyKey, Instant at) {}
