package dev.nagumalli.statemachine.engine;

import java.util.Map;

/**
 * @param expectedVersion the version the caller last saw (HTTP If-Match). A mismatch means someone
 *                        else moved the entity first, so we refuse rather than act on a stale picture.
 * @param idempotencyKey  retries with the same key return the original result instead of transitioning
 *                        twice; makes at-least-once callers (queues, agents, webhooks) safe.
 * @param data            merged into the entity in the same transaction and visible to the guard,
 *                        e.g. the customs documents that make {@code clear} legal.
 */
public record FireCommand(String entityId, String event, Long expectedVersion, String idempotencyKey,
                          String actor, Map<String, Object> data) {

    public static FireCommand of(String entityId, String event) {
        return new FireCommand(entityId, event, null, null, null, Map.of());
    }

    public FireCommand expectingVersion(long v) {
        return new FireCommand(entityId, event, v, idempotencyKey, actor, data);
    }

    public FireCommand withIdempotencyKey(String key) {
        return new FireCommand(entityId, event, expectedVersion, key, actor, data);
    }

    public FireCommand by(String who) {
        return new FireCommand(entityId, event, expectedVersion, idempotencyKey, who, data);
    }

    public FireCommand withData(Map<String, Object> d) {
        return new FireCommand(entityId, event, expectedVersion, idempotencyKey, actor, d);
    }
}
