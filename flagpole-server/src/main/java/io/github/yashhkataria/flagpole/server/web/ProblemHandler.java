package io.github.yashhkataria.flagpole.server.web;

import io.github.yashhkataria.flagpole.json.InvalidJsonException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns every failure into an RFC 9457 problem detail (Spring's own ones via the superclass). */
@RestControllerAdvice
class ProblemHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ProblemHandler.class);
  private static final String LOCK_NOT_AVAILABLE = "55P03";

  @ExceptionHandler
  ProblemDetail invalidJson(InvalidJsonException e) {
    return ApiException.invalid(e.errors()).getBody();
  }

  /** Postgres is unreachable, or a lock or statement timed out: the caller may retry. */
  @ExceptionHandler({
    DataAccessResourceFailureException.class,
    TransientDataAccessException.class,
    RecoverableDataAccessException.class,
    TransactionException.class
  })
  ResponseEntity<ProblemDetail> databaseUnavailable(Exception e) {
    log.warn("database unavailable or too slow", e);
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header(HttpHeaders.RETRY_AFTER, "5")
        .body(ApiException.unavailable("the database is unavailable or busy; try again").getBody());
  }

  /** Spring has no exception of its own for Postgres' lock timeout. */
  @ExceptionHandler
  ResponseEntity<ProblemDetail> uncategorized(UncategorizedSQLException e) {
    if (e.getSQLException() != null
        && LOCK_NOT_AVAILABLE.equals(e.getSQLException().getSQLState())) {
      return databaseUnavailable(e);
    }
    return ResponseEntity.internalServerError().body(unexpected(e));
  }

  @ExceptionHandler
  ProblemDetail unexpected(Exception e) {
    log.error("unexpected error", e);
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.INTERNAL_SERVER_ERROR, "unexpected error; see the server log");
  }
}
