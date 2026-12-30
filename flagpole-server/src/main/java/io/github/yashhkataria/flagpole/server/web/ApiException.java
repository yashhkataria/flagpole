package io.github.yashhkataria.flagpole.server.web;

import io.github.yashhkataria.flagpole.core.validate.ValidationError;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** A request that can't be served, with the problem detail (RFC 9457) the caller gets. */
public final class ApiException extends ErrorResponseException {

  private static final long serialVersionUID = 1L;

  private ApiException(HttpStatus status, String detail) {
    super(status, ProblemDetail.forStatusAndDetail(status, detail), null);
  }

  public static ApiException notFound(String what) {
    return new ApiException(HttpStatus.NOT_FOUND, what + " not found");
  }

  public static ApiException badRequest(String detail) {
    return new ApiException(HttpStatus.BAD_REQUEST, detail);
  }

  public static ApiException conflict(String detail) {
    return new ApiException(HttpStatus.CONFLICT, detail);
  }

  /** Someone else changed it since the caller read it. */
  public static ApiException versionConflict(int expected, int current) {
    ApiException e =
        conflict("version is now " + current + ", but If-Match was " + expected + "; reload it");
    e.getBody().setProperty("currentVersion", current);
    return e;
  }

  public static ApiException ifMatchRequired() {
    return new ApiException(
        HttpStatus.PRECONDITION_REQUIRED, "send If-Match with the version you are changing");
  }

  public static ApiException unavailable(String detail) {
    ApiException e = new ApiException(HttpStatus.SERVICE_UNAVAILABLE, detail);
    e.getHeaders().set(HttpHeaders.RETRY_AFTER, "5");
    return e;
  }

  /** The body is wrong; lists every problem with its path. */
  public static ApiException invalid(List<ValidationError> errors) {
    ApiException e = badRequest(errors.size() == 1 ? "1 problem" : errors.size() + " problems");
    e.getBody().setTitle("Validation failed");
    e.getBody().setProperty("errors", errors);
    return e;
  }
}
