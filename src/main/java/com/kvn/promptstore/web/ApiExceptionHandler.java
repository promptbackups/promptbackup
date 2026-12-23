package com.kvn.promptstore.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.exc.MismatchedInputException;

/**
 * Turns every error into an RFC 9457 problem detail whose {@code detail} is a plain sentence a person can act on: the
 * page shows it as it is and AI tools read it. Framework errors (bad JSON, wrong types, unknown addresses) are
 * rephrased the same way; anything unexpected becomes a 500 that says so and is logged with its stack trace.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    static final String UNEXPECTED = ErrorText.UNEXPECTED;

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail notFound(NotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(BadRequestException.class)
    ProblemDetail badRequest(BadRequestException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** 402, with a code, so a tool can tell "try again once there is room" from a request that is wrong. */
    @ExceptionHandler(PlanLimitException.class)
    ProblemDetail planLimit(PlanLimitException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.PAYMENT_REQUIRED, e.getMessage());
        problem.setProperty("code", PlanLimitException.CODE);
        return problem;
    }

    @ExceptionHandler(BadGatewayException.class)
    ProblemDetail badGateway(BadGatewayException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    ProblemDetail conflict(ConflictException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** The drive PromptBackup writes to is full: 507, with what to do. */
    @ExceptionHandler(InsufficientStorageException.class)
    ProblemDetail noSpace(InsufficientStorageException e) {
        log.warn("Not enough space: {}", e.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INSUFFICIENT_STORAGE, e.getMessage());
        problem.setTitle("Not enough space");
        return problem;
    }

    @ExceptionHandler(DatabaseUnavailableException.class)
    ProblemDetail unavailable(DatabaseUnavailableException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        problem.setTitle("Database unavailable");
        return problem;
    }

    /**
     * Data the database refuses (SQLState class 22, e.g. a NUL character) → 400; an unreachable, timed-out or
     * contended database → 503 "Database unavailable"; anything else → 500 "Database error" (logged with its cause).
     */
    @ExceptionHandler(DataAccessException.class)
    ProblemDetail database(DataAccessException e, HttpServletResponse response) {
        breakOffWhenStarted(e, response);
        return database(e);
    }

    public ProblemDetail database(DataAccessException e) {
        String state = sqlState(e);
        if (state != null && state.startsWith("22")) {
            String detail = "22021".equals(state) || "22P05".equals(state)
                    ? "The text contains a NUL character (U+0000), which can't be stored. Remove it and try again."
                    : "A value could not be stored: " + firstLine(e.getMostSpecificCause().getMessage());
            return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        }
        if (ErrorText.outOfMemory(e)) {
            return outOfMemory(e);
        }
        if (ErrorText.databaseOutOfMemory(e)) {
            return databaseOutOfMemory(e);
        }
        if (ErrorText.databaseUnreachable(e)) {
            return databaseDown(e);
        }
        log.error("Database error", e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "PromptBackup's database could not complete this request. Try again; if it keeps happening, "
                        + "the app's log has the details.");
        problem.setTitle("Database error");
        return problem;
    }

    @ExceptionHandler(TransactionException.class)
    ProblemDetail transaction(TransactionException e, HttpServletResponse response) {
        breakOffWhenStarted(e, response);
        return transaction(e);
    }

    /** A transaction that can't start (no connection) or can't commit: the database, not the request. */
    ProblemDetail transaction(TransactionException e) {
        if (ErrorText.outOfMemory(e)) {
            return outOfMemory(e);
        }
        if (ErrorText.databaseOutOfMemory(e)) {
            return databaseOutOfMemory(e);
        }
        if (ErrorText.databaseUnreachable(e)) {
            return databaseDown(e);
        }
        log.error("Database transaction failed", e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "PromptBackup's database could not complete this request. Try again; if it keeps happening, "
                        + "the app's log has the details.");
        problem.setTitle("Database error");
        return problem;
    }

    /** The app ran out of memory and is still running (an installed one ends instead): never "the database". */
    private static ProblemDetail outOfMemory(Throwable e) {
        log.error("Out of memory", e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ErrorText.OUT_OF_MEMORY);
        problem.setTitle("Out of memory");
        return problem;
    }

    /** PostgreSQL ran out of memory (SQLSTATE 53200): it answers, so it is not "unreachable". */
    private static ProblemDetail databaseOutOfMemory(Throwable e) {
        log.error("Database out of memory", e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                ErrorText.DATABASE_OUT_OF_MEMORY);
        problem.setTitle("Database out of memory");
        return problem;
    }

    private static ProblemDetail databaseDown(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        log.warn("Database unavailable: {}", firstLine(cause.getMessage()));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ErrorText.DATABASE_DOWN);
        problem.setTitle("Database unavailable");
        return problem;
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e, HttpServletRequest request, HttpServletResponse response) throws Exception {
        if (!clientGone(e)) {
            breakOffWhenStarted(e, response);
        }
        return unexpected(e, request);
    }

    /**
     * An answer already on its way (part of a download sent) can't become an error any more: the failure goes on to
     * the server, which logs it and ends the connection, so the browser or tool sees the answer broke off instead of
     * keeping what came as if it were whole.
     */
    private static <E extends Exception> void breakOffWhenStarted(E e, HttpServletResponse response) throws E {
        if (response.isCommitted()) {
            throw e;
        }
    }

    /** Anything not handled above is a bug or an unexpected failure: logged in full, answered in plain words. */
    ProblemDetail unexpected(Exception e, HttpServletRequest request) {
        if (clientGone(e)) {
            log.debug("The client went away during {} {}", request.getMethod(), request.getRequestURI());
            return null; // nobody is listening for an answer
        }
        if (ErrorText.outOfMemory(e)) {
            return outOfMemory(e);
        }
        if (ErrorText.databaseOutOfMemory(e)) {
            return databaseOutOfMemory(e);
        }
        if (ErrorText.databaseUnreachable(e)) {
            return databaseDown(e);
        }
        log.error("Unexpected error in {} {}", request.getMethod(), request.getRequestURI(), e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, UNEXPECTED);
        problem.setTitle("Unexpected error");
        return problem;
    }

    /** Framework errors (handled by the superclass) keep their status but get a plain-words detail. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        // some framework handlers leave the body to be built later (e.g. for an unknown address): build it here
        Object problemBody = body == null && ex instanceof ErrorResponse error ? error.getBody() : body;
        if (problemBody instanceof ProblemDetail problem) {
            String plain = statusCode.is5xxServerError() && !(ex instanceof AsyncRequestTimeoutException)
                    ? UNEXPECTED : plainMessage(ex, path(request));
            if (plain != null) {
                problem.setDetail(plain);
            }
        }
        if (statusCode.is5xxServerError() && !(ex instanceof AsyncRequestTimeoutException)) {
            log.error("Request failed: {}", path(request), ex);
        }
        return super.handleExceptionInternal(ex, problemBody, headers, statusCode, request);
    }

    /** The plain-words detail for a framework error, or null to keep Spring's own (e.g. a ResponseStatusException's). */
    static String plainMessage(Exception ex, String path) {
        return switch (ex) {
            case HttpMessageNotReadableException e -> unreadable(e);
            case MethodArgumentTypeMismatchException e -> wrongType(e.getName(), e.getRequiredType(), e.getValue());
            case TypeMismatchException e -> wrongType(e.getPropertyName(), e.getRequiredType(), e.getValue());
            case NoResourceFoundException e -> "There is nothing at " + path + ". Check the address.";
            case HttpRequestMethodNotSupportedException e -> e.getMethod() + " is not supported for " + path
                    + (e.getSupportedHttpMethods() == null || e.getSupportedHttpMethods().isEmpty() ? "."
                            : " (use " + join(e.getSupportedHttpMethods().stream().map(Object::toString).toList()) + ").");
            case HttpMediaTypeNotSupportedException e -> {
                List<String> types = types(e.getSupportedMediaTypes());
                String sent = e.getContentType() == null ? "" : " (it was sent as " + type(e.getContentType()) + ")";
                yield types.isEmpty() ? "This kind of content can't be sent here" + sent + "."
                        : "Send this as " + join(types) + sent + ".";
            }
            case HttpMediaTypeNotAcceptableException e -> types(e.getSupportedMediaTypes()).isEmpty()
                    ? "This address can't answer in the format that was asked for."
                    : "This address can only answer with " + join(types(e.getSupportedMediaTypes())) + ".";
            case MissingServletRequestParameterException e -> "The \"" + e.getParameterName() + "\" parameter is required.";
            case AsyncRequestTimeoutException e -> "This took too long and was stopped. Try again.";
            default -> null;
        };
    }

    private static String unreadable(HttpMessageNotReadableException e) {
        JacksonException json = find(e, JacksonException.class);
        if (json == null) {
            String message = e.getMessage();
            return message != null && message.startsWith("Required request body is missing")
                    ? "The request has no content: send the data as JSON." : "The request could not be read.";
        }
        String original = json.getOriginalMessage() == null ? "" : json.getOriginalMessage();
        if (original.startsWith("No content to map")) {
            return "The request has no content: send the data as JSON.";
        }
        String field = field(json);
        if (json instanceof InputCoercionException coercion) { // e.g. a number too large for its field
            return (field == null ? "A value" : "\"" + field + "\"") + " is out of range: it must be "
                    + describe(coercion.getTargetType()) + ".";
        }
        if (json instanceof StreamReadException) {
            return "The request is not valid JSON" + at(json.getLocation()) + ".";
        }
        if (json instanceof MismatchedInputException mismatch && mismatch.getTargetType() != null && field != null) {
            return "\"" + field + "\" has the wrong type: it must be " + describe(mismatch.getTargetType()) + ".";
        }
        return field == null ? "The request is not in the expected format." : "\"" + field + "\" is not in the expected format.";
    }

    private static String wrongType(String name, Class<?> required, Object value) {
        String got = value == null ? "" : String.valueOf(value);
        if (required != null && WHOLE.contains(box(required)) && got.matches("-?\\d+")) {
            return "\"" + name + "\" is out of range: " + got.length() + " digits is too many.";
        }
        return "\"" + name + "\" must be " + (required == null ? "something else" : describe(required))
                + (got.isEmpty() ? "" : " (got \"" + shorten(got) + "\")") + ".";
    }

    private static final List<Class<?>> WHOLE = List.of(Long.class, Integer.class, Short.class, Byte.class,
            java.math.BigInteger.class);
    private static final Map<Class<?>, Class<?>> BOXES = Map.of(long.class, Long.class, int.class, Integer.class,
            short.class, Short.class, byte.class, Byte.class, boolean.class, Boolean.class, double.class, Double.class,
            float.class, Float.class);

    private static Class<?> box(Class<?> type) {
        return BOXES.getOrDefault(type, type);
    }

    /** What a value of this type looks like, for a person. */
    static String describe(Class<?> type) {
        if (type == null) {
            return "something else";
        }
        Class<?> t = box(type);
        if (CharSequence.class.isAssignableFrom(t) || t == Character.class) {
            return "text";
        }
        if (WHOLE.contains(t)) {
            return "a whole number, like 42";
        }
        if (Number.class.isAssignableFrom(t)) {
            return "a number";
        }
        if (t == Boolean.class) {
            return "true or false";
        }
        if (Collection.class.isAssignableFrom(t) || t.isArray()) {
            return "a list, like [\"a\", \"b\"]";
        }
        if (t.getPackageName().equals("java.time")) {
            return "a date, like 2026-01-31, or a date and time, like 2026-01-31T12:00:00Z";
        }
        if (t.isEnum()) {
            return "one of " + join(java.util.Arrays.stream(t.getEnumConstants())
                    .map(c -> c.toString().toLowerCase(Locale.ROOT)).toList());
        }
        return "an object, like {\"name\": \"value\"}";
    }

    /** "items[1].prompt" from the JSON path of the error, or null at the top level. */
    private static String field(JacksonException e) {
        StringBuilder path = new StringBuilder();
        for (JacksonException.Reference ref : e.getPath()) {
            if (ref.getPropertyName() != null) {
                path.append(path.isEmpty() ? "" : ".").append(ref.getPropertyName());
            } else if (ref.getIndex() >= 0) {
                path.append('[').append(ref.getIndex()).append(']');
            }
        }
        return path.isEmpty() ? null : path.toString();
    }

    private static String at(TokenStreamLocation location) {
        return location == null || location.getLineNr() <= 0 ? ""
                : " (line " + location.getLineNr() + ", column " + location.getColumnNr() + ")";
    }

    private static List<String> types(List<MediaType> types) {
        return types.stream().filter(t -> !t.isWildcardType() && !t.isWildcardSubtype()
                && !t.getSubtype().startsWith("*")).map(ApiExceptionHandler::type).distinct().limit(3).toList();
    }

    private static String type(MediaType type) {
        return type.getType() + "/" + type.getSubtype();
    }

    private static String join(List<String> items) {
        if (items.size() <= 1) {
            return String.join("", items);
        }
        return String.join(", ", items.subList(0, items.size() - 1)) + " or " + items.getLast();
    }

    private static String shorten(String s) {
        return s.length() <= 40 ? s : s.substring(0, 40) + "…";
    }

    private static String path(WebRequest request) {
        return request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : "this address";
    }

    /** The browser or tool closed the connection: nothing to answer and nothing wrong with the app. */
    static boolean clientGone(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof AsyncRequestNotUsableException || t.getClass().getSimpleName().equals("ClientAbortException")) {
                return true;
            }
            if (t instanceof IOException && t.getMessage() != null) {
                String m = t.getMessage().toLowerCase(Locale.ROOT);
                if (m.contains("broken pipe") || m.contains("connection reset") || m.contains("connection was aborted")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static <T extends Throwable> T find(Throwable e, Class<T> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "no details";
        }
        int nl = message.indexOf('\n');
        return nl < 0 ? message : message.substring(0, nl);
    }
}
