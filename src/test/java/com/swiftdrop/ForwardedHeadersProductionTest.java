package com.swiftdrop;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that running behind an internal reverse proxy (Caddy on Docker bridge) with
 * {@code server.forward-headers-strategy=native} builds HTTPS Google OAuth2 redirect URIs,
 * sets Secure cookies, and disables Swagger UI when production flags are off.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:postgresql://tests-must-use-testcontainers.invalid:5432/none",
                "spring.datasource.username=tests-must-use-testcontainers",
                "spring.datasource.password=tests-must-use-testcontainers",
                "swiftdrop.security.jwt.secret=test-only-jwt-secret-0123456789-abcdefghijklmnopqrstuvwxyz",
                "swiftdrop.security.jwt.expiry-minutes=60",
                "swiftdrop.security.jwt.remember-me-days=7",
                "swiftdrop.security.cookie-secure=true",
                "swiftdrop.security.frontend-url=https://swiftdrop.example.com",
                "swiftdrop.security.google.client-id=prod-test-client.apps.googleusercontent.com",
                "swiftdrop.security.google.client-secret=prod-test-secret",
                "swiftdrop.seed.admin-email=admin@test.swiftdrop.lk",
                "swiftdrop.seed.admin-password=AdminPass123",
                "swiftdrop.seed.demo-users=false",
                "management.health.mail.enabled=false",
                "swiftdrop.mail.from=no-reply@test.swiftdrop.lk",
                "swiftdrop.security.verification-codes.secret=test-only-code-secret-0123456789-abcdefghijklmnop",
                "swiftdrop.webhooks.encryption-key=test-only-webhook-key-0123456789-abcdefghijklmnop",
                "swiftdrop.webhooks.allow-insecure-urls=false",
                "swiftdrop.webhooks.dispatcher.enabled=false",
                "swiftdrop.assistant.provider=rules",
                "swiftdrop.delivery.proof-photos.storage=memory",
                "spring.flyway.ignore-migration-patterns=",
                "server.forward-headers-strategy=native",
                "springdoc.swagger-ui.enabled=false",
                "springdoc.api-docs.enabled=false"
        }
)
@Import({TestcontainersConfiguration.class, TestDoublesConfiguration.class})
class ForwardedHeadersProductionTest {

    @LocalServerPort
    int port;

    @Test
    void oauthRedirectUsesForwardedHttpsOriginAndSecureCookie() throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/oauth2/authorization/google"))
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", "swiftdrop.example.com")
                .header("X-Forwarded-Port", "443")
                .header("X-Forwarded-For", "203.0.113.42")
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(302);
        String location = response.headers().firstValue("Location").orElse("");
        assertThat(location)
                .startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
                .contains("redirect_uri=https://swiftdrop.example.com/login/oauth2/code/google");

        String cookie = response.headers().allValues("Set-Cookie").stream()
                .filter(h -> h.startsWith("SD_OAUTH2_REQUEST="))
                .findFirst()
                .orElse("");
        assertThat(cookie).contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/");
    }

    @Test
    void swaggerIsDisabledWhenProductionFlagsAreOff() throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/swagger-ui.html"))
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(404);
    }
}
