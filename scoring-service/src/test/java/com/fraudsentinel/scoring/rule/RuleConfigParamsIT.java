package com.fraudsentinel.scoring.rule;

import com.fraudsentinel.scoring.TestcontainersConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** Đi qua REST thật: @Valid + Jackson + validateParams. Các nhánh của provider đã có ở RuleConfigProviderTest. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class RuleConfigParamsIT {

    @Value("${local.server.port}") int port;
    @Autowired RuleConfigProvider provider;
    @Autowired RuleConfigRepository repository;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void put_with_null_params_returns_400_and_keeps_the_rule_running() throws Exception {
        RuleConfigEntity before = repository.findById("BLACKLIST").orElseThrow();
        String body = "{\"enabled\":true,\"score\":%d,\"params\":null,\"version\":%d}"
                .formatted(before.getScore(), before.getVersion());

        HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/rules/BLACKLIST"))
                .header("Content-Type", "application/json")
                .header("X-Analyst-Id", "analyst-it")
                .PUT(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(repository.findById("BLACKLIST").orElseThrow().getVersion()).isEqualTo(before.getVersion());
        assertThat(provider.get("BLACKLIST").params()).isNotNull();
    }
}
