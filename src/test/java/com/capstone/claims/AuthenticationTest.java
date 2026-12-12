package com.capstone.claims;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.edge.EdgeDriver;
import org.openqa.selenium.edge.EdgeOptions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:claims-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "audit.reviewer-api=true", "audit.ai.endpoint=", "audit.ai.key=", "audit.ai.model="
})
class AuthenticationTest {
    private static final String PASSWORD = "Sample Passphrase 2026!";
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;

    @Test
    void protectsThePagesAndApiAndRequiresCsrfForChanges() throws Exception {
        var browser = new AuthTestClient(port);
        for (String path : new String[]{"/", "/index.html", "/history.html", "/samples/flagged-bill.txt"}) {
            var response = browser.get(path);
            assertThat(response.statusCode()).isEqualTo(302);
            assertThat(response.headers().firstValue("location").orElseThrow()).endsWith("/login.html");
        }
        assertThat(browser.get("/api/claims/history").statusCode()).isEqualTo(401);
        assertThat(browser.get("/login.html").statusCode()).isEqualTo(200);
        assertThat(browser.get("/register.html").statusCode()).isEqualTo(200);
        assertThat(browser.json("POST", "/auth/register", "{}", false).statusCode()).isEqualTo(403);
        assertThat(browser.json("DELETE", "/api/claims/1", null, true).statusCode()).isEqualTo(401);
    }

    @Test
    void validatesRegistrationStoresABcryptHashAndInvalidatesTheSessionOnLogout() throws Exception {
        var browser = new AuthTestClient(port);
        String username = newUsername();
        assertThat(browser.register("", PASSWORD, PASSWORD).body()).contains("Enter a username");
        assertThat(browser.register(username, "", "").body()).contains("Enter a password");
        assertThat(browser.register(username, "simple", "simple").body()).contains("at least 12");
        assertThat(browser.register(username, PASSWORD, "Another password 2026").body()).contains("do not match");
        assertThat(browser.register(username, PASSWORD, PASSWORD).statusCode()).isEqualTo(201);
        String anonymousId = browser.sessionId();
        var duplicate = browser.register(username.toUpperCase(java.util.Locale.ROOT), "Different Password 123", "Different Password 123");
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(duplicate.body()).contains("already taken");
        String hash = jdbc.queryForObject("SELECT password_hash FROM auth_accounts WHERE username=?", String.class, username);
        assertThat(hash).startsWith("$2").isNotEqualTo(PASSWORD);
        assertThat(encoder.matches(PASSWORD, hash)).isTrue();

        var invalid = browser.login(username, "wrong password");
        assertThat(invalid.statusCode()).isEqualTo(302);
        assertThat(invalid.headers().firstValue("location").orElseThrow()).contains("error=1");
        assertThat(browser.get("/api/claims/history").statusCode()).isEqualTo(401);
        var login = browser.login(username.toUpperCase(java.util.Locale.ROOT), PASSWORD);
        assertThat(login.statusCode()).isEqualTo(302);
        assertThat(login.headers().firstValue("location").orElseThrow()).endsWith("/");
        String signedInId = browser.sessionId();
        assertThat(signedInId).isNotEqualTo(anonymousId);
        assertThat(browser.get("/").statusCode()).isEqualTo(200);
        assertThat(browser.get("/history.html").statusCode()).isEqualTo(200);
        assertThat(browser.get("/api/claims/history").statusCode()).isEqualTo(200);
        assertThat(browser.json("POST", "/auth/logout", null, false).statusCode()).isEqualTo(403);
        var logout = browser.json("POST", "/auth/logout", null, true);
        assertThat(logout.statusCode()).isEqualTo(302);
        assertThat(logout.headers().firstValue("location").orElseThrow()).contains("logout=1");
        assertThat(browser.get("/api/claims/history").statusCode()).isEqualTo(401);
        var replay = HttpClient.newHttpClient().send(HttpRequest.newBuilder(browser.uri("/api/claims/history"))
                .header("Cookie", "JSESSIONID=" + signedInId).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(replay.statusCode()).isEqualTo(401);
    }

    @Test
    void registersSignsInAndSignsOutUsingThePages() {
        assumeTrue(Boolean.getBoolean("browserTests"), "Enable with -DbrowserTests=true.");
        var browser = new AuthTestClient(port);
        String username = newUsername();
        var driver = new EdgeDriver(new EdgeOptions().addArguments("--headless=new", "--window-size=1280,900"));
        try {
            var wait = new WebDriverWait(driver, Duration.ofSeconds(12));
            driver.get(browser.uri("/").toString());
            wait.until(page -> page.getCurrentUrl().endsWith("/login.html"));
            driver.findElement(By.linkText("Register")).click();
            driver.findElement(By.id("username")).sendKeys(username);
            driver.findElement(By.id("password")).sendKeys(PASSWORD);
            driver.findElement(By.cssSelector("[data-password=password]")).click();
            assertThat(driver.findElement(By.id("password")).getDomProperty("type")).isEqualTo("text");
            driver.findElement(By.cssSelector("[data-password=password]")).click();
            assertThat(driver.findElement(By.id("password")).getDomProperty("type")).isEqualTo("password");
            driver.findElement(By.id("confirm-password")).sendKeys(PASSWORD);
            driver.manage().window().setSize(new Dimension(420, 900));
            assertThat((Boolean) driver.executeScript("return document.documentElement.scrollWidth <= innerWidth")).isTrue();
            driver.findElement(By.cssSelector("#register-form button[type=submit]")).click();
            wait.until(page -> page.getCurrentUrl().contains("/login.html?registered=1"));
            wait.until(page -> page.findElement(By.id("auth-status")).getText().contains("Account created"));
            driver.findElement(By.id("username")).sendKeys(username);
            driver.findElement(By.id("password")).sendKeys(PASSWORD);
            driver.findElement(By.cssSelector("#login-form button[type=submit]")).click();
            wait.until(page -> page.findElement(By.id("claim-form")).isDisplayed());
            driver.manage().window().setSize(new Dimension(320, 900));
            assertThat((Boolean) driver.executeScript("return document.querySelector('header').scrollWidth <= innerWidth")).isTrue();
            driver.findElement(By.cssSelector("#logout-form button")).click();
            wait.until(page -> page.getCurrentUrl().contains("/login.html?logout=1"));
            wait.until(page -> page.findElement(By.id("auth-status")).getText().contains("logged out"));
            driver.get(browser.uri("/history.html").toString());
            wait.until(page -> page.getCurrentUrl().endsWith("/login.html"));
        } finally {
            driver.quit();
        }
    }

    private static String newUsername() {
        return "auth-" + UUID.randomUUID().toString().substring(0, 12);
    }
}
