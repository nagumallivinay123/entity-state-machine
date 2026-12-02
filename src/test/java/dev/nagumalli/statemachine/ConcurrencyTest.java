package dev.nagumalli.statemachine;

import static org.assertj.core.api.Assertions.assertThat;

import dev.nagumalli.statemachine.engine.FireCommand;
import dev.nagumalli.statemachine.engine.StateMachine;
import dev.nagumalli.statemachine.engine.TransitionException.InvalidTransition;
import dev.nagumalli.statemachine.engine.TransitionException.StaleVersion;
import dev.nagumalli.statemachine.engine.TransitionResult;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Many workers (or agents) acting on the same shipment at the same moment. */
@SpringBootTest
class ConcurrencyTest {

    static final int WORKERS = 16;

    @Autowired StateMachine sm;
    final ExecutorService pool = Executors.newFixedThreadPool(WORKERS);

    @AfterEach
    void shutdown() {
        pool.shutdownNow();
    }

    private String bookedShipment() {
        String id = sm.create("shipment", UUID.randomUUID().toString(), StateMachineTest.ROUTE, "test").id();
        sm.fire(FireCommand.of(id, "book"));
        return id;
    }

    private List<Object> race(Function<Integer, FireCommand> commandFor) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < WORKERS; i++) {
            int n = i;
            futures.add(pool.submit((Callable<Object>) () -> {
                go.await();
                try {
                    return sm.fire(commandFor.apply(n));
                } catch (RuntimeException e) {
                    return e;
                }
            }));
        }
        go.countDown();
        List<Object> outcomes = new ArrayList<>();
        for (Future<Object> f : futures) {
            try {
                outcomes.add(f.get());
            } catch (ExecutionException e) {
                outcomes.add(e.getCause());
            }
        }
        return outcomes;
    }

    @Test
    void conflictingDecisionsOnTheSameVersionHaveExactlyOneWinner() throws Exception {
        String id = bookedShipment();

        // Half the workers try to cancel, half try to pick up, all based on version 1.
        List<Object> outcomes = race(n -> FireCommand.of(id, n % 2 == 0 ? "cancel" : "pick_up").expectingVersion(1));

        assertThat(outcomes).filteredOn(TransitionResult.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(StaleVersion.class::isInstance).hasSize(WORKERS - 1);
        assertThat(sm.get(id).version()).isEqualTo(2);
        assertThat(sm.history(id)).hasSize(3);
    }

    @Test
    void withoutAVersionCheckLosersStillCannotMakeAnIllegalMove() throws Exception {
        String id = bookedShipment();

        List<Object> outcomes = race(n -> FireCommand.of(id, "pick_up"));

        assertThat(outcomes).filteredOn(TransitionResult.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(InvalidTransition.class::isInstance).hasSize(WORKERS - 1);
    }

    @Test
    void concurrentRetriesOfOneRequestApplyItOnce() throws Exception {
        String id = bookedShipment();

        List<Object> outcomes = race(n -> FireCommand.of(id, "pick_up").withIdempotencyKey("pickup-msg-7"));

        assertThat(outcomes).allMatch(TransitionResult.class::isInstance);
        assertThat(outcomes).map(TransitionResult.class::cast).filteredOn(r -> !r.replayed()).hasSize(1);
        assertThat(outcomes).map(TransitionResult.class::cast).allMatch(r -> r.version() == 2);
        assertThat(sm.history(id)).hasSize(3);
    }
}
