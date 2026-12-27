package ru.taskflow;

import static org.junit.jupiter.api.Assertions.*;

import java.net.*;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

class HttpTest {
  @Test
  void publicAndProtectedRoutes() throws Exception {
    try (var context =
            new SpringApplicationBuilder(TaskFlowApplication.class)
                .run(
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--spring.datasource.url=jdbc:h2:mem:testweb;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                    "--spring.datasource.hikari.maximum-pool-size=1",
                    "--spring.flyway.enabled=false",
                    "--taskflow.jwt-key=" + Base64.getEncoder().encodeToString(new byte[32]));
        var client = HttpClient.newHttpClient()) {
      int port = ((WebServerApplicationContext) context).getWebServer().getPort();
      var base = URI.create("http://127.0.0.1:" + port + "/api/v1/");
      TestSchema.create(context.getBean(org.springframework.jdbc.core.JdbcTemplate.class));
      for (String path :
          List.of(
              "health",
              "health/ready",
              "users/me",
              "projects",
              "admin/users",
              "tasks/" + UUID.randomUUID())) {
        var response =
            client.send(
                HttpRequest.newBuilder(base.resolve(path)).header("X-Request-ID", "test-1").build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(path.startsWith("health") ? 200 : 401, response.statusCode(), path);
        assertEquals("test-1", response.headers().firstValue("X-Request-ID").orElseThrow());
        assertEquals(
            "nosniff", response.headers().firstValue("X-Content-Type-Options").orElseThrow());
      }
      String account =
          """
                    {"email":"demo@example.test","password":"testing123","full_name":"Test"}
                    """;
      send(client, base, "auth/register", account, null, 201);
      send(client, base, "auth/register", account, null, 409);
      var pair = send(client, base, "auth/login", account, null, 200);
      String token = pair.get("access_token").asString();
      var me = send(client, base, "GET", "users/me", null, token, 200);
      assertEquals("user", me.get("role").asString());
      send(client, base, "PATCH", "users/me", "{\"full_name\":\" \"}", token, 422);
      var renamed =
          send(client, base, "PATCH", "users/me", "{\"full_name\":\"Renamed\"}", token, 200);
      assertEquals("Renamed", renamed.get("full_name").asString());
      send(
          client,
          base,
          "PATCH",
          "users/me",
          "{\"current_password\":\"wrong\",\"new_password\":\"Another123\"}",
          token,
          422);
      send(client, base, "POST", "auth/register", null, null, 422);
      send(client, base, "POST", "auth/register", "{", null, 400);
      send(client, base, "POST", "auth/register", "{}", null, 422);
      send(client, base, "POST", "auth/register", "x".repeat(1048577), null, 413);
      send(client, base, "DELETE", "auth/login", null, null, 405);
      send(client, base, "GET", "projects/invalid", null, token, 400);
      send(client, base, "GET", "not-found", null, token, 404);
      send(client, base, "GET", "admin/users", null, token, 403);
      var project = send(client, base, "projects", "{\"name\":\"Example\"}", token, 201);
      var task =
          send(
              client,
              base,
              "projects/" + project.get("id").asString() + "/tasks",
              "{\"title\":\"Demo\"}",
              token,
              201);
      var path = "tasks/" + task.get("id").asString();
      var list = "projects/" + project.get("id").asString() + "/tasks";
      send(
          client,
          base,
          "GET",
          list + "?priority=medium&status=todo&sort=-priority,title",
          null,
          token,
          200);
      send(client, base, "GET", list + "?sort=bad", null, token, 422);
      send(client, base, "GET", list + "?due_before=bad", null, token, 422);
      send(client, base, "GET", list + "?assignee_id=bad", null, token, 422);
      int version = task.get("version").asInt();
      String update = "{\"version\":" + version + ",\"status\":\"in_progress\"}";
      var changed = send(client, base, "PATCH", path, update, token, 200);
      assertEquals(version + 1, changed.get("version").asInt());
      assertEquals("in_progress", changed.get("status").asString());
      var conflict =
          send(
              client,
              base,
              "PATCH",
              path,
              "{\"version\":" + version + ",\"title\":\"Stale\"}",
              token,
              409);
      assertEquals("version_conflict", conflict.at("/error/code").asString());
      var saved = send(client, base, "GET", path, null, token, 200);
      assertEquals("Demo", saved.get("title").asString());
      assertEquals(version + 1, saved.get("version").asInt());
      send(client, base, path + "/comments", "{\"body\":\"Done\"}", token, 201);
      send(client, base, "DELETE", path, null, token, 204);
      send(client, base, "GET", path, null, token, 404);
      String refresh = "{\"refresh_token\":\"" + pair.get("refresh_token").asString() + "\"}";
      var next = send(client, base, "auth/refresh", refresh, null, 200);
      send(client, base, "auth/refresh", refresh, null, 401);
      send(
          client,
          base,
          "auth/refresh",
          "{\"refresh_token\":\"" + next.get("refresh_token").asString() + "\"}",
          null,
          401);
      send(
          client,
          base,
          "PATCH",
          "users/me",
          "{\"current_password\":\"testing123\",\"new_password\":\"Another123\"}",
          token,
          200);
      send(client, base, "auth/login", account, null, 401);
      send(client, base, "auth/login", account.replace("testing123", "Another123"), null, 200);
    }
  }

  private tools.jackson.databind.JsonNode send(
      HttpClient client, URI base, String path, String body, String token, int status)
      throws Exception {
    return send(client, base, "POST", path, body, token, status);
  }

  private tools.jackson.databind.JsonNode send(
      HttpClient client,
      URI base,
      String method,
      String path,
      String body,
      String token,
      int status)
      throws Exception {
    var request = HttpRequest.newBuilder(base.resolve(path));
    if (body != null) request.header("Content-Type", "application/json");
    request.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
    if (token != null) request.header("Authorization", "Bearer " + token);
    var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertEquals(status, response.statusCode(), method + " " + path);
    if (status == 204) assertTrue(response.body().isEmpty());
    return new tools.jackson.databind.ObjectMapper().readTree(response.body());
  }
}
