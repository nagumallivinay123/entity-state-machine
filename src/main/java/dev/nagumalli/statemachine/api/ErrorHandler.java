package dev.nagumalli.statemachine.api;

import dev.nagumalli.statemachine.engine.TransitionException;
import dev.nagumalli.statemachine.engine.TransitionException.GuardRejected;
import dev.nagumalli.statemachine.engine.TransitionException.IdempotencyConflict;
import dev.nagumalli.statemachine.engine.TransitionException.InvalidTransition;
import dev.nagumalli.statemachine.engine.TransitionException.StaleVersion;
import dev.nagumalli.statemachine.engine.TransitionException.UnknownEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Each failure gets a distinct status so a caller (or an agent) knows whether retrying can help. */
@RestControllerAdvice
class ErrorHandler {

    @ExceptionHandler(TransitionException.class)
    ProblemDetail handle(TransitionException ex) {
        HttpStatus status = switch (ex) {
            case UnknownEntity e -> HttpStatus.NOT_FOUND;
            case StaleVersion e -> HttpStatus.PRECONDITION_FAILED;   // re-read, then decide again
            case InvalidTransition e -> HttpStatus.CONFLICT;          // not legal from this state
            case GuardRejected e -> HttpStatus.UNPROCESSABLE_ENTITY;  // legal, but preconditions unmet
            case IdempotencyConflict e -> HttpStatus.UNPROCESSABLE_ENTITY;
            default -> HttpStatus.CONFLICT;
        };
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
        p.setTitle(ex.getClass().getSimpleName());
        if (ex instanceof InvalidTransition it) {
            p.setProperty("allowedEvents", it.allowed());
        }
        return p;
    }
}
