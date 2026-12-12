package com.capstone.claims;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

final class AuthTestClient {
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
    private final URI base;

    AuthTestClient(int port) { base = URI.create("http://127.0.0.1:" + port); }

    URI uri(String path) { return base.resolve(path); }
    HttpClient http() { return http; }

    HttpRequest.Builder request(String path, boolean withCsrf) throws Exception {
        var request = HttpRequest.newBuilder(uri(path));
        if (withCsrf) {
            var response = get("/auth/csrf");
            var token = mapper.readTree(response.body());
            request.header(token.path("headerName").asText(), token.path("token").asText());
        }
        return request;
    }

    HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> json(String method, String path, String body, boolean withCsrf) throws Exception {
        return http.send(request(path, withCsrf).header("Content-Type", "application/json").method(method,
                body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> register(String username, String password, String confirm) throws Exception {
        return json("POST", "/auth/register", mapper.writeValueAsString(Map.of(
                "username", username, "password", password, "confirmPassword", confirm)), true);
    }

    HttpResponse<String> login(String username, String password) throws Exception {
        return http.send(request("/auth/login", true).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
                        + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    String sessionId() {
        return cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("JSESSIONID"))
                .findFirst().orElseThrow().getValue();
    }
}
