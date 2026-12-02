package dev.nagumalli.statemachine.engine;

/** {@code replayed} is true when an idempotency key matched an earlier transition and nothing changed. */
public record TransitionResult(String entityId, String event, String fromState, String toState, long version,
                               boolean replayed) {}
