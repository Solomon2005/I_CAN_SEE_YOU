package ru.taskflow;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.util.UUID;
import org.slf4j.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class RequestFilter extends OncePerRequestFilter {
  private static final Logger LOG = LoggerFactory.getLogger(RequestFilter.class);
  private static final int LIMIT = 1024 * 1024;

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    long start = System.nanoTime();
    String id = request.getHeader("X-Request-ID");
    if (id == null || !id.matches("[A-Za-z0-9._:-]{1,128}")) id = UUID.randomUUID().toString();
    response.setHeader("X-Request-ID", id);
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader("X-Frame-Options", "DENY");
    try {
      if (request.getContentLengthLong() > LIMIT) {
        reject(response);
        return;
      }
      if (request.getContentLengthLong() < 0 && request.getHeader("Transfer-Encoding") != null) {
        byte[] bytes = request.getInputStream().readNBytes(LIMIT + 1);
        if (bytes.length > LIMIT) {
          reject(response);
          return;
        }
        chain.doFilter(
            new HttpServletRequestWrapper(request) {
              final ByteArrayInputStream stream = new ByteArrayInputStream(bytes);

              @Override
              public ServletInputStream getInputStream() {
                return new ServletInputStream() {
                  public int read() {
                    return stream.read();
                  }

                  public boolean isReady() {
                    return true;
                  }

                  public boolean isFinished() {
                    return stream.available() == 0;
                  }

                  public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                  }
                };
              }
            },
            response);
      } else chain.doFilter(request, response);
    } finally {
      LOG.atInfo()
          .addKeyValue("request_id", id)
          .addKeyValue("method", request.getMethod())
          .addKeyValue("path", request.getRequestURI())
          .addKeyValue("status", response.getStatus())
          .addKeyValue("duration_ms", (System.nanoTime() - start) / 1000000)
          .addKeyValue("user_id", request.getAttribute("user"))
          .log("HTTP");
    }
  }

  private void reject(HttpServletResponse response) throws IOException {
    response.setStatus(413);
    response.setContentType("application/json");
    response
        .getWriter()
        .write(
            """
                {"error":{"code":"payload_too_large","message":"Request exceeds 1 MiB","details":[]}}
                """);
  }
}
