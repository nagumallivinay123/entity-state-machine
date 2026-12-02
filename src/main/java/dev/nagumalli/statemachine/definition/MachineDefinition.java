package dev.nagumalli.statemachine.definition;

import java.util.List;

public record MachineDefinition(String machine, List<StateDef> states, List<TransitionDef> transitions) {

    /** From-state that matches any non-terminal state. */
    public static final String ANY = "*";
    /** To-state that resolves to the state the entity was in before the current one. */
    public static final String PREVIOUS = "$previous";

    public record StateDef(String name, boolean initial, boolean terminal) {}

    public record TransitionDef(String from, String event, String to, String guard) {}
}
