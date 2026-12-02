package dev.nagumalli.statemachine.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nagumalli.statemachine.engine.Guard;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Validates every machine definition on start-up and loads it into the database. */
@Component
public class DefinitionLoader implements ApplicationRunner {

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final ResourcePatternResolver resources;
    private final Set<String> guardNames;
    private final String pattern;

    public DefinitionLoader(JdbcClient jdbc, ObjectMapper json, ResourcePatternResolver resources,
                            Map<String, Guard> guards, @Value("${statemachine.definitions}") String pattern) {
        this.jdbc = jdbc;
        this.json = json;
        this.resources = resources;
        this.guardNames = guards.keySet();
        this.pattern = pattern;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        for (Resource r : resources.getResources(pattern)) {
            try (InputStream in = r.getInputStream()) {
                load(json.readValue(in, MachineDefinition.class));
            }
        }
    }

    /** Replaces the stored definition of this machine atomically. */
    @Transactional
    public void load(MachineDefinition def) {
        DefinitionValidator.validate(def, guardNames);

        Set<String> live = new HashSet<>(jdbc.sql("SELECT DISTINCT state FROM entity WHERE machine = ?")
                .param(def.machine()).query(String.class).list());
        def.states().forEach(s -> live.remove(s.name()));
        if (!live.isEmpty()) {
            throw new InvalidDefinitionException(def.machine(),
                    List.of("entities are still in state(s) " + live + " which this definition removes"));
        }

        jdbc.sql("DELETE FROM sm_transition WHERE machine = ?").param(def.machine()).update();
        jdbc.sql("DELETE FROM sm_state WHERE machine = ?").param(def.machine()).update();
        for (var s : def.states()) {
            jdbc.sql("INSERT INTO sm_state (machine, name, is_initial, is_terminal) VALUES (?, ?, ?, ?)")
                    .params(def.machine(), s.name(), s.initial(), s.terminal()).update();
        }
        for (var t : def.transitions()) {
            jdbc.sql("INSERT INTO sm_transition (machine, from_state, event, to_state, guard) VALUES (?, ?, ?, ?, ?)")
                    .params(def.machine(), t.from(), t.event(), t.to(), t.guard()).update();
        }
    }
}
