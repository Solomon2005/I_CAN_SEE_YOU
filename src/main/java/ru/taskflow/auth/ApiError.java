package ru.taskflow.auth;

public class ApiError extends RuntimeException {
  @java.io.Serial private static final long serialVersionUID = 1L;

  final int status;
  final String code;
  final String field;

  public ApiError(int status, String code) {
    this(status, code, null);
  }

  private ApiError(int status, String code, String field) {
    super(code.replace('_', ' '));
    this.status = status;
    this.code = code;
    this.field = field;
  }

  public static ApiError invalid(String field) {
    return new ApiError(422, "validation_error", field);
  }

  public static ApiError missing() {
    return new ApiError(404, "not_found");
  }

  public static ApiError forbidden() {
    return new ApiError(403, "forbidden");
  }

  static ApiError unauthorized() {
    return new ApiError(401, "unauthorized");
  }
}
