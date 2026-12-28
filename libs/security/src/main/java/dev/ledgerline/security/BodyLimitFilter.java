package dev.ledgerline.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses bodies that are larger than any of our APIs needs. Tomcat only limits forms, so a caller
 * could otherwise keep us parsing JSON for as long as it likes. It reads the whole body, because a
 * request doesn't have to say how long it is.
 */
public final class BodyLimitFilter extends OncePerRequestFilter {

    /** The largest thing anybody sends is a transaction with 50 entries: less than 10 KiB. */
    static final int MAX_BYTES = 64 * 1024;

    private final SecurityProblems problems;

    public BodyLimitFilter(SecurityProblems problems) {
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        byte[] body = request.getContentLengthLong() > MAX_BYTES
                ? null
                : request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (body == null || body.length > MAX_BYTES) {
            problems.send(
                    request,
                    response,
                    HttpStatus.CONTENT_TOO_LARGE,
                    "body-too-large",
                    "A body may have at most " + MAX_BYTES + " bytes.");
            return;
        }
        chain.doFilter(new BodyWasRead(request, body), response);
    }

    private static final class BodyWasRead extends HttpServletRequestWrapper {

        private final ServletInputStream body;

        private BodyWasRead(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = new Replay(new ByteArrayInputStream(body));
        }

        @Override
        public ServletInputStream getInputStream() {
            return body;
        }
    }

    private static final class Replay extends ServletInputStream {

        private final ByteArrayInputStream bytes;

        private Replay(ByteArrayInputStream bytes) {
            this.bytes = bytes;
        }

        @Override
        public int read() {
            return bytes.read();
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            return bytes.read(target, offset, length);
        }

        @Override
        public boolean isFinished() {
            return bytes.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException("nothing here reads asynchronously");
        }
    }
}
