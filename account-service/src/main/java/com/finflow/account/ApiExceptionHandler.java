package com.finflow.account;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(AccountExceptions.NotFound.class)
    public ProblemDetail notFound(AccountExceptions.NotFound e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(AccountExceptions.InsufficientFunds.class)
    public ProblemDetail insufficientFunds(AccountExceptions.InsufficientFunds e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
    }

    @ExceptionHandler(AccountExceptions.CurrencyMismatch.class)
    public ProblemDetail currencyMismatch(AccountExceptions.CurrencyMismatch e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
    }

    @ExceptionHandler(AccountExceptions.IdempotencyConflict.class)
    public ProblemDetail idempotencyConflict(AccountExceptions.IdempotencyConflict e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** Two concurrent first-time requests with the same operationId: the loser lands here. */
    @ExceptionHandler(DuplicateKeyException.class)
    public ProblemDetail duplicateKey(DuplicateKeyException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "A conflicting request with the same identifier was processed concurrently");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
