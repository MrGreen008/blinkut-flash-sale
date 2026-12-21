package dev.blinkut.common;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

public final class HttpClients {
    private HttpClients() {}

    public static RestClient.Builder at(String url) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(2000);
        return RestClient.builder().requestFactory(factory).baseUrl(url);
    }
}
