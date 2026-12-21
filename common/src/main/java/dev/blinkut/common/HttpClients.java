package dev.blinkut.common;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

public final class HttpClients {
    private HttpClients() {}

    public static RestClient.Builder at(String url) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeout("HTTP_CONNECT_TIMEOUT_MS", 1000));
        factory.setReadTimeout(timeout("HTTP_READ_TIMEOUT_MS", 2000));
        return RestClient.builder().requestFactory(factory).baseUrl(url)
                .requestInterceptor((request, body, execution) -> {
                    request.getHeaders().set(Correlation.HEADER, Correlation.current().toString());
                    return execution.execute(request, body);
                });
    }

    private static int timeout(String key, int fallback) {
        String value = System.getenv(key);
        int result = value == null ? fallback : Integer.parseInt(value);
        if (result <= 0) throw new IllegalArgumentException(key + " must be positive");
        return result;
    }
}
