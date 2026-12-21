package dev.blinkut.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class SafeDataErrors {
    private static final Logger log = LoggerFactory.getLogger(SafeDataErrors.class);

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Void> databaseError(DataAccessException exception) {
        // PostgreSQL error detail can contain an entire row, including caller-provided fields.
        log.atError().addKeyValue("operation", "database_request").addKeyValue("outcome", "ERROR")
                .addKeyValue("exception", exception.getClass().getSimpleName()).log("Database request failed");
        return ResponseEntity.internalServerError().build();
    }
}
