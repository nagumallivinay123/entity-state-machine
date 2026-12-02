package dev.nagumalli.statemachine.api;

import dev.nagumalli.statemachine.engine.Entity;
import dev.nagumalli.statemachine.engine.FireCommand;
import dev.nagumalli.statemachine.engine.HistoryEntry;
import dev.nagumalli.statemachine.engine.StateMachine;
import dev.nagumalli.statemachine.engine.TransitionResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/shipments")
public class ShipmentController {

    private static final String MACHINE = "shipment";
    private final StateMachine machine;

    public ShipmentController(StateMachine machine) {
        this.machine = machine;
    }

    public record EntityView(Entity entity, List<String> allowedEvents) {}

    @PostMapping
    public ResponseEntity<EntityView> create(@RequestBody(required = false) Map<String, Object> data,
                                             @RequestHeader(value = "X-Actor", required = false) String actor) {
        Entity e = machine.create(MACHINE, UUID.randomUUID().toString(), data == null ? Map.of() : data, actor);
        return ResponseEntity.status(HttpStatus.CREATED).eTag(etag(e.version())).body(view(e));
    }

    @GetMapping("/{id}")
    public ResponseEntity<EntityView> get(@PathVariable String id) {
        Entity e = machine.get(id);
        return ResponseEntity.ok().eTag(etag(e.version())).body(view(e));
    }

    @GetMapping("/{id}/history")
    public List<HistoryEntry> history(@PathVariable String id) {
        machine.get(id);
        return machine.history(id);
    }

    /**
     * {@code If-Match} carries the version the caller acted on; {@code Idempotency-Key} makes
     * retries from queues, webhooks and agents safe.
     */
    @PostMapping("/{id}/events/{event}")
    public ResponseEntity<TransitionResult> fire(@PathVariable String id, @PathVariable String event,
                                                 @RequestBody(required = false) Map<String, Object> data,
                                                 @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                                 @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                 @RequestHeader(value = "X-Actor", required = false) String actor) {
        FireCommand cmd = FireCommand.of(id, event).withIdempotencyKey(key).by(actor)
                .withData(data == null ? Map.of() : data);
        if (ifMatch != null) {
            cmd = cmd.expectingVersion(Long.parseLong(ifMatch.replace("\"", "").replace("W/", "")));
        }
        TransitionResult r = machine.fire(cmd);
        return ResponseEntity.ok().eTag(etag(r.version())).body(r);
    }

    private EntityView view(Entity e) {
        return new EntityView(e, machine.allowedEvents(e.id()));
    }

    private static String etag(long version) {
        return "\"" + version + "\"";
    }
}
