package ru.ckp.identity;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ReadListener;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** Bounds chunked JSON bodies too, before Jackson allocates the document tree. */
final class RequestGuard extends OncePerRequestFilter {
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private final Set<String> origins;
    RequestGuard(String origins) { this.origins = Arrays.stream(origins.split(",")).map(String::trim).collect(Collectors.toSet()); }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        boolean write = !Set.of("GET", "HEAD", "OPTIONS").contains(request.getMethod());
        String origin = request.getHeader("Origin");
        if (write && (!"true".equals(request.getHeader("X-CKP-Request")) || (origin != null && !origins.contains(origin)))) {
            reject(response, 403, "FORBIDDEN", "Запрос отклонён"); return;
        }
        if (!write) { chain.doFilter(request,response); return; }
        if (request.getContentLengthLong() > MAX_BYTES) { reject(response, 413, "PAYLOAD_TOO_LARGE", "Слишком большой запрос"); return; }
        byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES) { reject(response, 413, "PAYLOAD_TOO_LARGE", "Слишком большой запрос"); return; }
        if (body.length > 0 && (request.getContentType() == null || !request.getContentType().toLowerCase(java.util.Locale.ROOT).startsWith("application/json"))) {
            reject(response, 415, "UNSUPPORTED_MEDIA_TYPE", "Требуется application/json"); return;
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() {
                var input = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    public int read() { return input.read(); }
                    public int read(byte[] b, int off, int len) { return input.read(b,off,len); }
                    public boolean isFinished() { return input.available() == 0; }
                    public boolean isReady() { return true; }
                    public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException("Synchronous request"); }
                };
            }
        },response);
    }

    private static void reject(HttpServletResponse response, int status, String code, String message) throws IOException {
        // sendError triggers a container ERROR dispatch, whose authentication could replace this status.
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }
}
