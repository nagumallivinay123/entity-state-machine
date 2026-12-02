package dev.nagumalli.statemachine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.nagumalli.statemachine.definition.DefinitionLoader;
import dev.nagumalli.statemachine.definition.InvalidDefinitionException;
import dev.nagumalli.statemachine.definition.MachineDefinition;
import dev.nagumalli.statemachine.engine.Entity;
import dev.nagumalli.statemachine.engine.FireCommand;
import dev.nagumalli.statemachine.engine.HistoryEntry;
import dev.nagumalli.statemachine.engine.StateMachine;
import dev.nagumalli.statemachine.engine.TransitionException.GuardRejected;
import dev.nagumalli.statemachine.engine.TransitionException.IdempotencyConflict;
import dev.nagumalli.statemachine.engine.TransitionException.InvalidTransition;
import dev.nagumalli.statemachine.engine.TransitionException.StaleVersion;
import dev.nagumalli.statemachine.engine.TransitionResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
class StateMachineTest {

    static final Map<String, Object> ROUTE = Map.of("origin", "INMAA", "destination", "NLRTM", "consignee", "Acme BV");
    static final Map<String, Object> DOCS = Map.of("documents",
            Map.of("commercial_invoice", true, "packing_list", true, "bill_of_lading", true));

    @Autowired StateMachine sm;
    @Autowired JdbcClient jdbc;
    @Autowired DefinitionLoader loader;

    private String newShipment(Map<String, Object> data) {
        return sm.create("shipment", UUID.randomUUID().toString(), data, "test").id();
    }

    private TransitionResult fire(String id, String event) {
        return sm.fire(FireCommand.of(id, event));
    }

    private String atPort() {
        String id = newShipment(ROUTE);
        for (String e : List.of("book", "pick_up", "depart", "arrive_port")) {
            fire(id, e);
        }
        return id;
    }

    @Test
    void walksAShipmentFromDraftToDeliveredAndRecordsEveryStep() {
        String id = atPort();
        sm.fire(FireCommand.of(id, "clear").withData(DOCS));
        fire(id, "dispatch");
        fire(id, "deliver");

        Entity done = sm.get(id);
        assertThat(done.state()).isEqualTo("DELIVERED");
        assertThat(done.version()).isEqualTo(7);
        assertThat(sm.history(id)).extracting(HistoryEntry::event)
                .containsExactly("create", "book", "pick_up", "depart", "arrive_port", "clear", "dispatch", "deliver");
        assertThat(sm.allowedEvents(id)).isEmpty();
    }

    @Test
    void rejectsAnIllegalEventAndSaysWhatIsAllowed() {
        String id = newShipment(ROUTE);

        assertThatThrownBy(() -> fire(id, "deliver"))
                .isInstanceOfSatisfying(InvalidTransition.class,
                        e -> assertThat(e.allowed()).containsExactly("book", "cancel", "flag_exception"));
        assertThat(sm.get(id).version()).isZero();
    }

    @Test
    void guardBlocksBookingWithoutARoute() {
        String id = newShipment(Map.of("origin", "INMAA"));

        assertThatThrownBy(() -> fire(id, "book"))
                .isInstanceOf(GuardRejected.class)
                .hasMessageContaining("destination, consignee");
        assertThat(sm.get(id).state()).isEqualTo("DRAFT");
    }

    @Test
    void guardSeesDataSentWithTheEventAndTheDataIsSavedAtomically() {
        String id = atPort();
        assertThatThrownBy(() -> sm.fire(FireCommand.of(id, "clear").withData(Map.of("documents", Map.of("packing_list", true)))))
                .isInstanceOf(GuardRejected.class)
                .hasMessageContaining("commercial_invoice, bill_of_lading");
        assertThat(sm.get(id).data()).doesNotContainKey("documents");

        sm.fire(FireCommand.of(id, "clear").withData(DOCS));
        assertThat(sm.get(id).data()).containsKey("documents");
    }

    @Test
    void exceptionCanBeRaisedFromAnyLiveStateAndResolvesBackToWhereItWas() {
        String id = atPort();
        fire(id, "hold");
        fire(id, "flag_exception");
        assertThat(sm.allowedEvents(id)).containsExactly("resolve");

        TransitionResult resolved = fire(id, "resolve");
        assertThat(resolved.toState()).isEqualTo("CUSTOMS_HOLD");
    }

    @Test
    void wildcardDoesNotApplyToTerminalStates() {
        String id = newShipment(ROUTE);
        fire(id, "cancel");

        assertThatThrownBy(() -> fire(id, "flag_exception")).isInstanceOf(InvalidTransition.class);
    }

    @Test
    void retryWithTheSameIdempotencyKeyDoesNotTransitionTwice() {
        String id = newShipment(ROUTE);
        TransitionResult first = sm.fire(FireCommand.of(id, "book").withIdempotencyKey("booking-req-42"));
        TransitionResult retry = sm.fire(FireCommand.of(id, "book").withIdempotencyKey("booking-req-42"));

        assertThat(first.replayed()).isFalse();
        assertThat(retry.replayed()).isTrue();
        assertThat(retry.version()).isEqualTo(first.version());
        assertThat(sm.history(id)).hasSize(2);
    }

    @Test
    void reusingAnIdempotencyKeyForADifferentEventIsAnError() {
        String id = newShipment(ROUTE);
        sm.fire(FireCommand.of(id, "book").withIdempotencyKey("k1"));

        assertThatThrownBy(() -> sm.fire(FireCommand.of(id, "cancel").withIdempotencyKey("k1")))
                .isInstanceOf(IdempotencyConflict.class);
    }

    @Test
    void staleExpectedVersionIsRefused() {
        String id = newShipment(ROUTE);
        fire(id, "book");

        assertThatThrownBy(() -> sm.fire(FireCommand.of(id, "cancel").expectingVersion(0)))
                .isInstanceOf(StaleVersion.class);
        assertThat(sm.get(id).state()).isEqualTo("BOOKED");
    }

    @Test
    void historyCannotBeRewrittenEvenWithRawSql() {
        String id = newShipment(ROUTE);

        assertThatThrownBy(() -> jdbc.sql("UPDATE transition_log SET to_state = 'DELIVERED' WHERE entity_id = ?")
                .param(id).update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM transition_log WHERE entity_id = ?").param(id).update())
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void reloadingADefinitionThatStrandsLiveEntitiesIsRefused() {
        String id = newShipment(ROUTE);
        fire(id, "book");

        var shrunk = new MachineDefinition("shipment",
                List.of(new MachineDefinition.StateDef("DRAFT", true, false),
                        new MachineDefinition.StateDef("CANCELLED", false, true)),
                List.of(new MachineDefinition.TransitionDef("DRAFT", "cancel", "CANCELLED", null)));

        assertThatThrownBy(() -> loader.load(shrunk))
                .isInstanceOf(InvalidDefinitionException.class)
                .hasMessageContaining("BOOKED");
        assertThat(sm.allowedEvents(id)).contains("pick_up");
    }
}
