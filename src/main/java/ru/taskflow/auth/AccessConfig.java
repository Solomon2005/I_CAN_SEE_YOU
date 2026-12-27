package ru.taskflow.auth;

import jakarta.servlet.http.*;
import java.util.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

@Configuration
class AccessConfig implements WebMvcConfigurer {
  @org.springframework.beans.factory.annotation.Value("${CORS_ORIGINS:}")
  private String origins;

  @Override
  public void addCorsMappings(CorsRegistry registry) {
    if (!origins.isBlank())
      registry
          .addMapping("/api/v1/**")
          .allowedOrigins(origins.split(","))
          .allowedMethods("GET", "POST", "PATCH", "DELETE", "OPTIONS");
  }

  private final JdbcTemplate db;
  private final Tokens tokens;

  AccessConfig(JdbcTemplate db, Tokens tokens) {
    this.db = db;
    this.tokens = tokens;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(
            new HandlerInterceptor() {
              @Override
              public boolean preHandle(
                  HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (org.springframework.web.cors.CorsUtils.isPreFlightRequest(request)) return true;
                UUID user = tokens.verify(request.getHeader("Authorization"));
                var roles =
                    db.queryForList(
                        "select role from users where id=? and is_active", String.class, user);
                if (roles.isEmpty()) throw ApiError.unauthorized();
                request.setAttribute("user", user);
                request.setAttribute("admin", roles.getFirst().equals("admin"));
                return true;
              }
            })
        .addPathPatterns("/api/v1/**")
        .excludePathPatterns(
            "/api/v1/health",
            "/api/v1/health/ready",
            "/api/v1/auth/register",
            "/api/v1/auth/login",
            "/api/v1/auth/refresh");
  }
}
