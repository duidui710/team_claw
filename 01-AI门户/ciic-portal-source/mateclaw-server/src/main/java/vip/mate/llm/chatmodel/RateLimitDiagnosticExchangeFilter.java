package vip.mate.llm.chatmodel;

import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;


/**
 * WebClient (streaming) counterpart of {@link RateLimitDiagnosticInterceptor}.
 *
 * <p>On 429, logs allowlisted request metadata and the
 * {@code anthropic-ratelimit-*} response headers. Delegates constant and
 * formatting logic to the shared statics on {@link RateLimitDiagnosticInterceptor}.
 */
class RateLimitDiagnosticExchangeFilter implements ExchangeFilterFunction {

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        // Pass through the same request, without copying or consuming its body.
        return next.exchange(request).doOnNext(response -> {
            if (response.statusCode().value() == 429) {
                RateLimitDiagnosticInterceptor.logRequestHeaders(request.headers());
                RateLimitDiagnosticInterceptor.logResponseHeaders(
                        response.headers().asHttpHeaders());
            }
        });
    }
}
