package dev.blinkut.tests;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
abstract class Cluster {
    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17-alpine")
            .withPassword(UUID.randomUUID().toString());
    static final String INTERNAL = UUID.randomUUID().toString();
    static final String SECRET = UUID.randomUUID().toString();
    static final String JWT = UUID.randomUUID().toString();
    static final ObjectMapper JSON = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newHttpClient();

    record App(ServletWebServerApplicationContext context) implements AutoCloseable {
        String url() {
            return "http://127.0.0.1:" + context.getWebServer().getPort();
        }

        JdbcTemplate db() {
            return context.getBean(JdbcTemplate.class);
        }

        HttpResponse<String> call(String path, String body, String... headers) throws Exception {
            var builder = HttpRequest.newBuilder(URI.create(url() + path)).header("Content-Type", "application/json");
            if (body != null) builder.POST(HttpRequest.BodyPublishers.ofString(body));
            if (headers.length > 0) builder.headers(headers);
            return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }

        JsonNode ok(String path, String body, String... headers) throws Exception {
            var response = call(path, body, headers);
            org.junit.jupiter.api.Assertions.assertEquals(200, response.statusCode(), response::body);
            return JSON.readTree(response.body());
        }

        @Override
        public void close() {
            context.close();
        }
    }

    static App start(Class<?> type, String schema, String... extra) {
        var args = new ArrayList<>(List.of(
                "--spring.main.banner-mode=off", "--logging.level.root=WARN",
                "--spring.datasource.url=" + PG.getJdbcUrl() + (PG.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + schema,
                "--spring.datasource.username=" + PG.getUsername(), "--spring.datasource.password=" + PG.getPassword(),
                "--spring.flyway.schemas=" + schema, "--JWT_SECRET=" + JWT, "--INTERNAL_TOKEN=" + INTERNAL,
                "--WEBHOOK_SECRET=" + SECRET));
        if (java.util.Arrays.stream(extra).noneMatch(s -> s.startsWith("--server.port="))) {
            args.add("--server.port=0");
        }
        args.addAll(List.of(extra));
        return new App((ServletWebServerApplicationContext) new SpringApplicationBuilder(type)
                .run(args.toArray(String[]::new)));
    }
}
