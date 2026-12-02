package dev.nagumalli.statemachine.engine;

import java.util.Map;
import java.util.Optional;

/**
 * A business rule protecting a transition. The definition names the guard (its bean name);
 * the implementation lives in code where it can be unit-tested and reviewed.
 */
@FunctionalInterface
public interface Guard {

    /**
     * @param proposed the entity with the event's data already merged in
     * @return empty to allow the transition, or a human-readable reason to block it
     */
    Optional<String> check(Entity proposed, Map<String, Object> payload);
}
