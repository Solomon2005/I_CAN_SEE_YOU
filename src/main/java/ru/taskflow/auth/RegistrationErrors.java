package ru.taskflow.auth;

import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
class RegistrationErrors {
  @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
  ResponseEntity<?> unsupportedMedia() {
    return api(new ApiError(415, "unsupported_media_type"));
  }

  @ExceptionHandler(
      org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
  ResponseEntity<?> badParameter() {
    return api(new ApiError(400, "bad_request"));
  }

  @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
  ResponseEntity<?> missing() {
    return api(ApiError.missing());
  }

  @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
  ResponseEntity<?> method() {
    return api(new ApiError(405, "method_not_allowed"));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<?> unexpected(Exception ex) {
    org.slf4j.LoggerFactory.getLogger(RegistrationErrors.class)
        .error("Request failed: {}", ex.getClass().getName());
    return api(new ApiError(500, "internal_error"));
  }

  @ExceptionHandler(ApiError.class)
  ResponseEntity<?> api(ApiError e) {
    return ResponseEntity.status(e.status)
        .headers(
            headers -> {
              if (e.status == 429) headers.set("Retry-After", "60");
            })
        .body(
            Map.of(
                "error",
                new ErrorBody(
                    e.code,
                    e.getMessage(),
                    e.field == null ? List.of() : List.of(new Detail(e.field, "invalid")))));
  }

  record Detail(String field, String issue) {}

  record ErrorBody(String code, String message, List<Detail> details) {}

  @ExceptionHandler(MissingRegistration.class)
  ResponseEntity<?> missingRegistration() {
    return error(
        422,
        "validation_error",
        "Проверьте поля запроса",
        List.of(
            new Detail("email", "required"),
            new Detail("password", "required"),
            new Detail("full_name", "required")));
  }

  private ResponseEntity<?> error(int status, String code, String message, List<Detail> details) {
    return ResponseEntity.status(status)
        .body(Map.of("error", new ErrorBody(code, message, details)));
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  ResponseEntity<?> invalid(MethodArgumentNotValidException ex) {
    var details =
        ex.getBindingResult().getFieldErrors().stream()
            .map(
                e ->
                    new Detail(
                        e.getField().equals("fullName") ? "full_name" : e.getField(),
                        "NotBlank".equals(e.getCode()) ? "required" : "invalid_format"))
            .distinct()
            .toList();
    return error(422, "validation_error", "Проверьте поля запроса", details);
  }

  @ExceptionHandler(PasswordTooLong.class)
  ResponseEntity<?> tooLong() {
    return error(
        422,
        "validation_error",
        "Максимум 72 байта UTF-8 для BCrypt",
        List.of(new Detail("password", "too_long")));
  }

  @ExceptionHandler(EmailTaken.class)
  ResponseEntity<?> duplicate() {
    return error(409, "email_taken", "Email уже зарегистрирован", List.of());
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<?> malformed() {
    return error(400, "bad_request", "Некорректный JSON", List.of());
  }
}
