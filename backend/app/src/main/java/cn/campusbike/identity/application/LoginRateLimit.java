package cn.campusbike.identity.application;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LoginRateLimit {
  private final int maxAttempts;
  private final long windowNanos;
  private final Map<String, Integer> attemptsBySource = new HashMap<>();
  private long windowStart = System.nanoTime();

  public LoginRateLimit(
      @Value("${campus.identity.login-max-attempts}") int maxAttempts,
      @Value("${campus.identity.login-window-seconds}") int windowSeconds) {
    if (maxAttempts < 1 || windowSeconds < 1) {
      throw new IllegalArgumentException("登录频率限制必须为正数");
    }
    this.maxAttempts = maxAttempts;
    this.windowNanos = TimeUnit.SECONDS.toNanos(windowSeconds);
  }

  public synchronized void recordAttempt(String source) {
    long now = System.nanoTime();
    if (now - windowStart >= windowNanos) {
      attemptsBySource.clear();
      windowStart = now;
    }
    int attempts = attemptsBySource.getOrDefault(source, 0);
    if (attempts >= maxAttempts) {
      throw new LoginRateLimitException();
    }
    attemptsBySource.put(source, attempts + 1);
  }
}
