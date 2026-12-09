package com.github.echodot69420.fakeartist;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Checks that the generated OpenAPI spec and Swagger UI match the endpoints the README documents. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OpenApiDocsIT {
    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Tag("NON-REQ")
    @Test
    @SuppressWarnings("unchecked")
    void generatedSpecListsEveryDocumentedEndpoint() {
        ResponseEntity<Map> response = restTemplate.getForEntity(baseUrl("/v3/api-docs"), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Map<String, Object>> paths = (Map<String, Map<String, Object>>) response.getBody().get("paths");
        assertThat(paths.get("/host")).containsKey("post");
        assertThat(paths.get("/connect")).containsKey("post");
        assertThat(paths.get("/quit")).containsKey("post");
        assertThat(paths.get("/game/{code}")).containsKey("get");
        assertThat(paths.get("/health")).containsKey("get");
    }

    @Tag("NON-REQ")
    @Test
    void swaggerUiIsServedAtDocs() {
        // /docs redirects to the Swagger UI page; TestRestTemplate follows the redirect.
        ResponseEntity<String> response = restTemplate.getForEntity(baseUrl("/docs"), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("swagger-ui");
    }

    private String baseUrl(String path) {
        return "http://localhost:" + port + path;
    }
}
