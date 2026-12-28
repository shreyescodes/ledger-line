package dev.ledgerline.reconciliation.adapter.out.http;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.reconciliation.application.Unavailable;
import dev.ledgerline.reconciliation.domain.TenantId;
import dev.ledgerline.security.Caller;
import java.io.IOException;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

/** Calls another Ledgerline service, and tells a clear "no" from everything that isn't an answer. */
final class ServiceClient {

    private static final Logger LOG = LoggerFactory.getLogger(ServiceClient.class);
    private static final String PROBLEM = "urn:ledgerline:problem:";
    /** Problems that say "not now" and not "no". */
    private static final Set<String> TEMPORARY = Set.of("posting-contention", "idempotency-key-in-use");
    /** Refusals of our access, which say nothing about what we asked. */
    private static final Set<Integer> NO_ACCESS = Set.of(401, 403, 429);

    private final String name;
    private final RestClient http;

    ServiceClient(String name, RestClient http) {
        this.name = name;
        this.http = http;
    }

    /** The service refused, and will do so again. */
    static final class ProblemException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;

        ProblemException(String code, String detail) {
            super(detail);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    private record Problem(String type, String detail) {}

    <T> T get(TenantId tenant, Class<T> answer, String path, Object... variables) {
        return exchange(
                "GET " + path, http.get().uri(path, variables).header(Caller.TENANT_HEADER, tenant.toString()), answer);
    }

    /**
     * Sends a change.
     *
     * @param key may be null if the change is idempotent by itself
     * @param body may be null
     */
    <T> T send(
            HttpMethod method,
            TenantId tenant,
            IdempotencyKey key,
            Object body,
            Class<T> answer,
            String path,
            Object... variables) {
        RestClient.RequestBodySpec request =
                http.method(method).uri(path, variables).header(Caller.TENANT_HEADER, tenant.toString());
        if (key != null) {
            request.header(IdempotencyKey.HEADER, key.value());
        }
        if (body != null) {
            request.body(body);
        }
        return exchange(method + " " + path, request, answer);
    }

    private <T> T exchange(String what, RestClient.RequestHeadersSpec<?> request, Class<T> answer) {
        try {
            return request.exchange((_, response) -> read(what, response, answer));
        } catch (RestClientException e) {
            throw new Unavailable("no usable answer from " + name + " to " + what, e);
        }
    }

    private <T> T read(String what, ConvertibleClientHttpResponse response, Class<T> type) throws IOException {
        int status = response.getStatusCode().value();
        if (status / 100 == 2) {
            T answer = response.bodyTo(type);
            if (answer != null) {
                return answer;
            }
        } else if (NO_ACCESS.contains(status)) {
            LOG.warn("{} refused us access to {} with status {}", name, what, status);
        } else if (status / 100 == 4) {
            Problem problem = response.bodyTo(Problem.class);
            // Only the service's own refusals count, not a 404 from a wrong address.
            if (problem != null && problem.type() != null && problem.type().startsWith(PROBLEM)) {
                String code = problem.type().substring(PROBLEM.length());
                if (!TEMPORARY.contains(code)) {
                    throw new ProblemException(code, problem.detail());
                }
            }
        }
        throw new Unavailable(name + " answered " + what + " with status " + status, null);
    }
}
