package dev.nagumalli.statemachine.engine;

import static dev.nagumalli.statemachine.definition.MachineDefinition.ANY;
import static dev.nagumalli.statemachine.definition.MachineDefinition.PREVIOUS;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nagumalli.statemachine.engine.TransitionException.GuardRejected;
import dev.nagumalli.statemachine.engine.TransitionException.IdempotencyConflict;
import dev.nagumalli.statemachine.engine.TransitionException.InvalidTransition;
import dev.nagumalli.statemachine.engine.TransitionException.StaleVersion;
import dev.nagumalli.statemachine.engine.TransitionException.UnknownEntity;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves entities between states. Every state change goes through {@link #fire}.
 *
 * <p>One transition is one database transaction that locks the entity row, checks the definition,
 * runs the guard, compare-and-swaps the version and appends to the history. All of it happens or
 * none of it does, so the entity's state and its history can never disagree.
 */
@Service
public class StateMachine {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final Map<String, Guard> guards;
    private final ObjectMapper json;
    private final Clock clock;

    public StateMachine(JdbcClient jdbc, Map<String, Guard> guards, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.guards = guards;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public Entity create(String machine, String id, Map<String, Object> data, String actor) {
        String initial = jdbc.sql("SELECT name FROM sm_state WHERE machine = ? AND is_initial")
                .param(machine).query(String.class).optional()
                .orElseThrow(() -> new IllegalArgumentException("no machine named '" + machine + "' is loaded"));
        OffsetDateTime now = now();
        jdbc.sql("INSERT INTO entity (id, machine, state, version, state_entered_at, data) VALUES (?, ?, ?, 0, ?, ?)")
                .params(id, machine, initial, now, toJson(data)).update();
        appendLog(id, null, initial, "create", 0, actor, null, now);
        return get(id);
    }

    @Transactional
    public TransitionResult fire(FireCommand cmd) {
        // Lock first, then check the idempotency key: a concurrent retry with the same key
        // waits here and then sees the first attempt's log row instead of racing past it.
        Entity entity = lockForUpdate(cmd.entityId());

        if (cmd.idempotencyKey() != null) {
            Optional<TransitionResult> prior = replay(cmd);
            if (prior.isPresent()) {
                return prior.get();
            }
        }
        if (cmd.expectedVersion() != null && cmd.expectedVersion() != entity.version()) {
            throw new StaleVersion(entity.id(), cmd.expectedVersion(), entity.version());
        }

        Transition t = findTransition(entity, cmd.event())
                .orElseThrow(() -> new InvalidTransition(entity, cmd.event(), allowedEvents(entity)));

        Map<String, Object> merged = new HashMap<>(entity.data());
        merged.putAll(cmd.data());
        if (t.guard() != null) {
            Entity proposed = new Entity(entity.id(), entity.machine(), entity.state(), entity.version(),
                    entity.stateEnteredAt(), Map.copyOf(merged));
            guards.get(t.guard()).check(proposed, cmd.data()).ifPresent(reason -> {
                throw new GuardRejected(cmd.event(), t.guard(), reason);
            });
        }

        String toState = PREVIOUS.equals(t.toState()) ? previousState(entity) : t.toState();
        long newVersion = entity.version() + 1;
        OffsetDateTime now = now();

        int updated = jdbc.sql("""
                        UPDATE entity SET state = ?, version = ?, state_entered_at = ?, data = ?
                        WHERE id = ? AND version = ?""")
                .params(toState, newVersion, now, toJson(merged), entity.id(), entity.version())
                .update();
        // Can't happen while we hold the row lock; kept so the invariant survives someone
        // removing FOR UPDATE or moving to optimistic-only locking.
        if (updated != 1) {
            throw new StaleVersion(entity.id(), entity.version(), -1);
        }

        appendLog(entity.id(), entity.state(), toState, cmd.event(), newVersion, cmd.actor(), cmd.idempotencyKey(), now);
        return new TransitionResult(entity.id(), cmd.event(), entity.state(), toState, newVersion, false);
    }

    @Transactional(readOnly = true)
    public Entity get(String id) {
        return jdbc.sql("SELECT * FROM entity WHERE id = ?").param(id).query(this::mapEntity).optional()
                .orElseThrow(() -> new UnknownEntity(id));
    }

    @Transactional(readOnly = true)
    public List<String> allowedEvents(String id) {
        return allowedEvents(get(id));
    }

    @Transactional(readOnly = true)
    public List<HistoryEntry> history(String id) {
        return jdbc.sql("""
                        SELECT from_state, to_state, event, version, actor, idempotency_key, at
                        FROM transition_log WHERE entity_id = ? ORDER BY seq""")
                .param(id)
                .query((rs, n) -> new HistoryEntry(rs.getString("from_state"), rs.getString("to_state"),
                        rs.getString("event"), rs.getLong("version"), rs.getString("actor"),
                        rs.getString("idempotency_key"), instant(rs, "at")))
                .list();
    }

    private record Transition(String event, String toState, String guard) {}

    private Entity lockForUpdate(String id) {
        return jdbc.sql("SELECT * FROM entity WHERE id = ? FOR UPDATE").param(id).query(this::mapEntity).optional()
                .orElseThrow(() -> new UnknownEntity(id));
    }

    /** Exact match wins; otherwise a '*' transition, but never out of a terminal state or into itself. */
    private Optional<Transition> findTransition(Entity e, String event) {
        Optional<Transition> exact = transitionFrom(e.machine(), e.state(), event);
        if (exact.isPresent() || isTerminal(e)) {
            return exact;
        }
        return transitionFrom(e.machine(), ANY, event).filter(t -> !t.toState().equals(e.state()));
    }

    private Optional<Transition> transitionFrom(String machine, String from, String event) {
        return jdbc.sql("SELECT event, to_state, guard FROM sm_transition WHERE machine = ? AND from_state = ? AND event = ?")
                .params(machine, from, event)
                .query((rs, n) -> new Transition(rs.getString("event"), rs.getString("to_state"), rs.getString("guard")))
                .optional();
    }

    private boolean isTerminal(Entity e) {
        return jdbc.sql("SELECT is_terminal FROM sm_state WHERE machine = ? AND name = ?")
                .params(e.machine(), e.state()).query(Boolean.class).optional().orElse(false);
    }

    private List<String> allowedEvents(Entity e) {
        List<String> candidates = jdbc.sql("SELECT event FROM sm_transition WHERE machine = ? AND from_state IN (?, ?)")
                .params(e.machine(), e.state(), ANY).query(String.class).list();
        return new TreeSet<>(candidates).stream().filter(ev -> findTransition(e, ev).isPresent()).toList();
    }

    private String previousState(Entity e) {
        return jdbc.sql("""
                        SELECT from_state FROM transition_log
                        WHERE entity_id = ? AND to_state = ? ORDER BY seq DESC LIMIT 1""")
                .params(e.id(), e.state()).query(String.class).optional()
                .orElseThrow(() -> new TransitionException(e.id() + ": no previous state to return to from " + e.state()));
    }

    private Optional<TransitionResult> replay(FireCommand cmd) {
        return jdbc.sql("""
                        SELECT event, from_state, to_state, version FROM transition_log
                        WHERE entity_id = ? AND idempotency_key = ?""")
                .params(cmd.entityId(), cmd.idempotencyKey())
                .query((rs, n) -> {
                    String usedFor = rs.getString("event");
                    if (!usedFor.equals(cmd.event())) {
                        throw new IdempotencyConflict(cmd.entityId(), cmd.idempotencyKey(), usedFor, cmd.event());
                    }
                    return new TransitionResult(cmd.entityId(), usedFor, rs.getString("from_state"),
                            rs.getString("to_state"), rs.getLong("version"), true);
                })
                .optional();
    }

    private void appendLog(String entityId, String from, String to, String event, long version, String actor,
                           String key, OffsetDateTime at) {
        jdbc.sql("""
                        INSERT INTO transition_log (entity_id, from_state, to_state, event, version, actor, idempotency_key, at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(entityId, from, to, event, version, actor, key, at).update();
    }

    private Entity mapEntity(ResultSet rs, int n) throws SQLException {
        try {
            return new Entity(rs.getString("id"), rs.getString("machine"), rs.getString("state"),
                    rs.getLong("version"), instant(rs, "state_entered_at"), json.readValue(rs.getString("data"), MAP));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("corrupt data for entity " + rs.getString("id"), ex);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private String toJson(Map<String, Object> data) {
        try {
            return json.writeValueAsString(data == null ? Map.of() : data);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("entity data must be JSON-serialisable", ex);
        }
    }
}
