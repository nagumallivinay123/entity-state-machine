package dev.nagumalli.statemachine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.nagumalli.statemachine.definition.DefinitionValidator;
import dev.nagumalli.statemachine.definition.InvalidDefinitionException;
import dev.nagumalli.statemachine.definition.MachineDefinition;
import dev.nagumalli.statemachine.definition.MachineDefinition.StateDef;
import dev.nagumalli.statemachine.definition.MachineDefinition.TransitionDef;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DefinitionValidatorTest {

    private static StateDef state(String name) {
        return new StateDef(name, false, false);
    }

    private static TransitionDef t(String from, String event, String to) {
        return new TransitionDef(from, event, to, null);
    }

    private static List<String> problems(List<StateDef> states, List<TransitionDef> transitions) {
        try {
            DefinitionValidator.validate(new MachineDefinition("m", states, transitions), Set.of("known"));
            return List.of();
        } catch (InvalidDefinitionException e) {
            return e.problems();
        }
    }

    private static final StateDef START = new StateDef("START", true, false);
    private static final StateDef DONE = new StateDef("DONE", false, true);

    @Test
    void acceptsAMinimalFlow() {
        assertThat(problems(List.of(START, DONE), List.of(t("START", "finish", "DONE")))).isEmpty();
    }

    @Test
    void rejectsDeadEndStates() {
        assertThat(problems(List.of(START, state("STUCK"), DONE),
                List.of(t("START", "go", "STUCK"), t("START", "finish", "DONE"))))
                .anyMatch(p -> p.contains("STUCK has no way out"));
    }

    @Test
    void rejectsUnreachableStates() {
        assertThat(problems(List.of(START, state("ORPHAN"), DONE),
                List.of(t("START", "finish", "DONE"), t("ORPHAN", "finish", "DONE"))))
                .anyMatch(p -> p.contains("ORPHAN is unreachable"));
    }

    @Test
    void rejectsLeavingATerminalState() {
        assertThat(problems(List.of(START, DONE), List.of(t("START", "finish", "DONE"), t("DONE", "reopen", "START"))))
                .anyMatch(p -> p.contains("terminal state DONE"));
    }

    @Test
    void rejectsUnknownStatesAndGuards() {
        assertThat(problems(List.of(START, DONE), List.of(
                t("START", "finish", "DONE"),
                t("START", "teleport", "NOWHERE"),
                new TransitionDef("START", "guarded", "DONE", "noSuchGuard"))))
                .anyMatch(p -> p.contains("unknown to-state NOWHERE"))
                .anyMatch(p -> p.contains("guard 'noSuchGuard' has no implementation"));
    }

    @Test
    void rejectsDuplicateTransitionsAndMissingInitialState() {
        assertThat(problems(List.of(state("A"), DONE), List.of(t("A", "go", "DONE"), t("A", "go", "DONE"))))
                .anyMatch(p -> p.contains("exactly one initial state"))
                .anyMatch(p -> p.contains("duplicate transition"));
    }

    @Test
    void wildcardCountsAsAWayOutOfEveryNonTerminalState() {
        assertThat(problems(List.of(START, state("A"), state("ERROR"), DONE), List.of(
                t("START", "go", "A"),
                t("*", "fail", "ERROR"),
                t("ERROR", "give_up", "DONE"))))
                .isEmpty();
    }

    @Test
    void reportsEveryProblemAtOnce() {
        assertThatThrownBy(() -> DefinitionValidator.validate(new MachineDefinition("m",
                List.of(state("A"), state("B")), List.of()), Set.of()))
                .isInstanceOf(InvalidDefinitionException.class)
                .hasMessageContaining("A has no way out")
                .hasMessageContaining("B has no way out");
    }
}
