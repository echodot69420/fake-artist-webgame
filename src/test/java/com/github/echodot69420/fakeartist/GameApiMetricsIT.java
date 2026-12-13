package com.github.echodot69420.fakeartist;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Checks the fakeartist.games.hosted counter as an operator sees it, through /actuator/metrics. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GameApiMetricsIT {
    @Autowired
    private TestRestTemplate restTemplate;

    @Tag("NFR-12")
    @Test
    void hostingAGameAddsOneToHostedCounter() {
        double before = hostedCount();

        assertThat(host("Alice", "Space")).isEqualTo(HttpStatus.OK);

        assertThat(hostedCount()).isEqualTo(before + 1);
    }

    @Tag("NFR-12")
    @Test // theme passes @Valid but is empty after trim, so the request is rejected inside GameService
    void rejectedHostRequestDoesNotChangeHostedCounter() {
        double before = hostedCount();

        assertThat(host("Alice", "   ")).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        assertThat(hostedCount()).isEqualTo(before);
    }

    private Object host(String username, String theme) {
        return restTemplate.postForEntity("/host", Map.of("username", username, "theme", theme), Map.class)
                .getStatusCode();
    }

    private double hostedCount() {
        ResponseEntity<JsonNode> response =
                restTemplate.getForEntity("/actuator/metrics/fakeartist.games.hosted", JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode measurement = response.getBody().path("measurements").path(0);
        assertThat(measurement.path("statistic").asText()).isEqualTo("COUNT");
        return measurement.path("value").asDouble();
    }
}
