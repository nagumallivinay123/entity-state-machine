package dev.nagumalli.statemachine.definition;

import static dev.nagumalli.statemachine.definition.MachineDefinition.ANY;
import static dev.nagumalli.statemachine.definition.MachineDefinition.PREVIOUS;

import dev.nagumalli.statemachine.definition.MachineDefinition.StateDef;
import dev.nagumalli.statemachine.definition.MachineDefinition.TransitionDef;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Rejects a broken flow when it is loaded (CI, app start-up), not when the first
 * shipment reaches the state nobody can leave.
 */
public final class DefinitionValidator {

    private DefinitionValidator() {}

    public static void validate(MachineDefinition def, Set<String> knownGuards) {
        List<String> problems = new ArrayList<>();
        Map<String, StateDef> states = new LinkedHashMap<>();
        for (StateDef s : def.states()) {
            if (states.put(s.name(), s) != null) {
                problems.add("duplicate state " + s.name());
            }
        }

        List<String> initial = states.values().stream().filter(StateDef::initial).map(StateDef::name).toList();
        if (initial.size() != 1) {
            problems.add("expected exactly one initial state, found " + (initial.isEmpty() ? "none" : initial));
        }
        Set<String> terminal = states.values().stream().filter(StateDef::terminal).map(StateDef::name)
                .collect(Collectors.toSet());
        Set<String> nonTerminal = new HashSet<>(states.keySet());
        nonTerminal.removeAll(terminal);

        Map<String, Set<String>> outgoing = new HashMap<>();
        states.keySet().forEach(s -> outgoing.put(s, new HashSet<>()));
        Set<String> seen = new HashSet<>();

        for (TransitionDef t : def.transitions()) {
            String label = t.from() + " --" + t.event() + "--> " + t.to();
            if (!seen.add(t.from() + "|" + t.event())) {
                problems.add("duplicate transition " + label);
            }
            if (!ANY.equals(t.from()) && !states.containsKey(t.from())) {
                problems.add(label + ": unknown from-state " + t.from());
            }
            if (!PREVIOUS.equals(t.to()) && !states.containsKey(t.to())) {
                problems.add(label + ": unknown to-state " + t.to());
            }
            if (terminal.contains(t.from())) {
                problems.add(label + ": terminal state " + t.from() + " cannot have outgoing transitions");
            }
            if (t.guard() != null && !knownGuards.contains(t.guard())) {
                problems.add(label + ": guard '" + t.guard() + "' has no implementation");
            }
            Set<String> sources = ANY.equals(t.from()) ? nonTerminal : Set.of(t.from());
            for (String s : sources) {
                if (outgoing.containsKey(s) && !t.to().equals(s)) {
                    outgoing.get(s).add(t.to());
                }
            }
        }

        for (String s : new TreeSet<>(nonTerminal)) {
            if (outgoing.get(s).isEmpty()) {
                problems.add("non-terminal state " + s + " has no way out (dead end)");
            }
        }

        if (initial.size() == 1) {
            Set<String> reachable = reachableFrom(initial.getFirst(), outgoing);
            for (String s : new TreeSet<>(states.keySet())) {
                if (!reachable.contains(s)) {
                    problems.add("state " + s + " is unreachable from " + initial.getFirst());
                }
            }
        }

        if (!problems.isEmpty()) {
            throw new InvalidDefinitionException(def.machine(), problems);
        }
    }

    private static Set<String> reachableFrom(String start, Map<String, Set<String>> outgoing) {
        Set<String> seen = new HashSet<>(Set.of(start));
        ArrayDeque<String> queue = new ArrayDeque<>(seen);
        while (!queue.isEmpty()) {
            for (String next : outgoing.getOrDefault(queue.poll(), Set.of())) {
                if (!PREVIOUS.equals(next) && seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return seen;
    }
}
