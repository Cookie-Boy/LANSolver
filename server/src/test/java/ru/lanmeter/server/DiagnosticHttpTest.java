package ru.lanmeter.server;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import javax.sql.DataSource;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:foundation;DB_CLOSE_DELAY=-1")
class DiagnosticHttpTest {
    @LocalServerPort int port;

    @Autowired DataSource dataSource;

    @Test
    void startsWithDatabaseAndExposesDiagnosticAndMonitoringApi() throws Exception {
        try (var connection = dataSource.getConnection()) {
            assertTrue(connection.isValid(1));
        }
        try (var client = HttpClient.newHttpClient()) {
            var health = client.send(request("/api/health"), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertEquals(
                    "application/json", health.headers().firstValue("content-type").orElseThrow());
            var diagnostic = JsonMapper.builder().build().readTree(health.body());
            assertEquals("LANSolver", diagnostic.path("application").asString());
            assertEquals("UP", diagnostic.path("status").asString());
            assertEquals("foundation", diagnostic.path("stage").asString());
            assertEquals(
                    200,
                    client.send(request("/api/v1/nodes"), HttpResponse.BodyHandlers.discarding())
                            .statusCode());
        }
    }

    private HttpRequest request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
    }
}
