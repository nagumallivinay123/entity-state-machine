# entity-state-machine

A database-driven state machine for long-lived business entities, in Java 21 and Spring Boot.
The worked example is a freight shipment moving from booking to delivery, with customs holds and
exceptions along the way.

```
DRAFT ─book─▶ BOOKED ─pick_up─▶ PICKED_UP ─depart─▶ IN_TRANSIT ─arrive_port─▶ AT_PORT
  │             │                                                          │      │
cancel        cancel                                                      hold  clear
  ▼             ▼                                                           ▼      ▼
CANCELLED ◀─────┘                                              CUSTOMS_HOLD ─clear─▶ CUSTOMS_CLEARED
                                                                                         │ dispatch
any live state ─flag_exception─▶ EXCEPTION ─resolve─▶ (back where it was)                ▼
                                                                DELIVERED ◀─deliver─ OUT_FOR_DELIVERY
```

## Run it

```bash
./mvnw verify          # 23 tests, no Docker needed (H2 in PostgreSQL mode)
./mvnw spring-boot:run
```

```bash
curl -s -XPOST localhost:8080/shipments -H 'Content-Type: application/json' \
  -d '{"origin":"INMAA","destination":"NLRTM","consignee":"Acme BV"}'
curl -s -XPOST localhost:8080/shipments/<id>/events/book -H 'If-Match: "0"' -H 'Idempotency-Key: req-1'
curl -s localhost:8080/shipments/<id>/history
```

## Why it is designed this way

**1. The flow is data; the rules are code.** States and transitions live in tables
(`sm_state`, `sm_transition`), loaded from [`shipment.json`](src/main/resources/machines/shipment.json).
Changing a flow (adding a customs-inspection step for one lane, say) is a reviewed data change,
not if/else spread across services. Guards stay in Java (`ShipmentGuards`) because business
rules need unit tests and code review. The definition only names which guard protects a transition.

**2. Bad flows fail at load, not in production.** `DefinitionValidator` rejects dead-end states,
unreachable states, transitions out of terminal states, unknown states and guards with no
implementation. It reports every problem at once. The loader also refuses a new definition that
would remove a state live entities are still in.

**3. One transition = one transaction.** `StateMachine.fire` locks the row (`SELECT … FOR UPDATE`),
checks the transition, runs the guard, compare-and-swaps `version` and appends to `transition_log`,
all in one transaction. State and history can't disagree.

**4. Concurrency is the normal case.** Ops users, carrier webhooks and AI agents all act on the
same shipment. Callers send the version they decided on (`If-Match`). If someone else moved first
they get `412`, re-read and decide again, rather than cancelling a shipment that was already
picked up. `ConcurrencyTest` races 16 workers to show exactly one wins.

**5. Retries are safe.** An `Idempotency-Key` makes a retried request return the original result
instead of transitioning twice. This is what at-least-once queues and agent tool-call retries need.
The key is checked *after* taking the row lock, so concurrent retries see each other.

**6. History is append-only, enforced by the database.** Triggers reject `UPDATE`/`DELETE` on
`transition_log`. A generic PATCH endpoint or a fix-up script cannot quietly rewrite what happened.

**7. Errors tell the caller what to do.** `409` illegal from this state (with `allowedEvents`),
`422` legal but preconditions unmet (the guard's reason), `412` stale, re-read. An agent or a UI
can act on that without parsing messages.

**8. Exceptions are reachable from everywhere.** `*` transitions apply to any non-terminal state,
and `$previous` returns an entity to where it was. A failure can always be recorded, from any
in-flight state, so one failure can't hide another.

## Layout

| Path | What |
|---|---|
| `engine/StateMachine.java` | `create`, `fire`, `allowedEvents`, `history` |
| `definition/` | definition model, validator, start-up loader |
| `freight/ShipmentGuards.java` | `hasRoute`, `customsDocumentsComplete` |
| `api/` | REST endpoints and the error-to-status mapping |
| `db/migration/V1__state_machine.sql` | schema, indexes, append-only triggers |

## Not built here (on purpose)

- **Side effects.** Notifying a customer on `deliver` should go through a transactional outbox
  written in the same transaction as the transition, not a call made inside it.
- **Timeouts.** "In `CUSTOMS_HOLD` for 72h → `flag_exception`" is a scheduled query over the
  `(machine, state, state_entered_at)` index that fires with a deterministic idempotency key,
  so several reaper instances can run safely.
