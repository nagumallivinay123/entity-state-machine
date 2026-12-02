package dev.nagumalli.statemachine.engine;

import java.util.List;

public class TransitionException extends RuntimeException {

    public TransitionException(String message) {
        super(message);
    }

    public static class UnknownEntity extends TransitionException {
        public UnknownEntity(String id) {
            super("no entity " + id);
        }
    }

    public static class InvalidTransition extends TransitionException {
        private final List<String> allowed;

        public InvalidTransition(Entity e, String event, List<String> allowed) {
            super("'%s' is not allowed from %s; allowed: %s".formatted(event, e.state(), allowed));
            this.allowed = allowed;
        }

        public List<String> allowed() {
            return allowed;
        }
    }

    public static class GuardRejected extends TransitionException {
        public GuardRejected(String event, String guard, String reason) {
            super("'%s' blocked by %s: %s".formatted(event, guard, reason));
        }
    }

    public static class StaleVersion extends TransitionException {
        public StaleVersion(String id, long expected, long actual) {
            super("%s: expected version %d, found %d".formatted(id, expected, actual));
        }
    }

    public static class IdempotencyConflict extends TransitionException {
        public IdempotencyConflict(String id, String key, String usedFor, String requested) {
            super("%s: idempotency key '%s' was already used for '%s', not '%s'".formatted(id, key, usedFor, requested));
        }
    }
}
