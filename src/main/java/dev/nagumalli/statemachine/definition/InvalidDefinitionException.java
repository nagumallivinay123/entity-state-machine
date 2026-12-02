package dev.nagumalli.statemachine.definition;

import java.util.List;

public class InvalidDefinitionException extends RuntimeException {

    private final List<String> problems;

    public InvalidDefinitionException(String machine, List<String> problems) {
        super("invalid definition for '" + machine + "':\n  - " + String.join("\n  - ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
