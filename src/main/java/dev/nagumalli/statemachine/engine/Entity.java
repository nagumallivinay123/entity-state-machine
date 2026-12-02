package dev.nagumalli.statemachine.engine;

import java.time.Instant;
import java.util.Map;

public record Entity(String id, String machine, String state, long version, Instant stateEnteredAt,
                     Map<String, Object> data) {}
