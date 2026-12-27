package ru.taskflow.auth;

import java.util.*;
import org.springframework.stereotype.Component;

@Component
class LoginLimit {
  private final Map<String, Deque<Long>> attempts = new HashMap<>();
  private long cleanup;

  synchronized void check(String key, long now) {
    if (now >= cleanup) {
      attempts.values().removeIf(q -> q.getLast() <= now - 60000);
      cleanup = now + 60000;
    }
    var times = attempts.computeIfAbsent(key, k -> new ArrayDeque<>());
    while (!times.isEmpty() && times.getFirst() <= now - 60000) times.removeFirst();
    if (times.size() >= 5) throw new ApiError(429, "rate_limited");
    times.addLast(now);
  }
}
