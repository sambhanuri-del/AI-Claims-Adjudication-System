package com.capstone.claims;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.edge.EdgeDriver;
import org.openqa.selenium.edge.EdgeOptions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:claims-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "audit.ai.endpoint=", "audit.ai.key=", "audit.ai.model="
})
class ClaimWorkflowTest {
    private static final String HIGH_BILL = """
            ITEM|CBC|Complete blood count|50000
            ITEM|CBC|Complete blood count|50000
            ITEM|PHYSIO|Physiotherapy session|1100
            """;
    private static final String POLICY = """
            CLAUSE|CBC|COVERED|Section 2.1. Blood tests are covered.
            CLAUSE|PHYSIO|EXCLUDED|Section 4.3. Outpatient physiotherapy is excluded.
            """;
    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Test
    void flagsClaimAndRecordsExactlyOneFinalDecision() throws Exception {
        var created = submit(HIGH_BILL, "bill.txt", POLICY, "101100.00");
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode result = json.readTree(created.body());
        assertThat(result.at("/claim/risk").asText()).isEqualTo("HIGH");
        assertThat(result.at("/claim/status").asText()).isEqualTo("FLAGGED");
        assertThat(result.at("/audit/analysis/findings").size()).isEqualTo(4);
        assertThat(created.body()).contains("Section 4.3");
        long id = result.at("/claim/id").asLong();
        assertThat(decide(id, "REJECTED").statusCode()).isEqualTo(200);
        assertThat(decide(id, "APPROVED").statusCode()).isEqualTo(409);

        var reloaded = client.send(HttpRequest.newBuilder(uri("/api/claims/" + id)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode detail = json.readTree(reloaded.body());
        assertThat(detail.at("/claim/status").asText()).isEqualTo("REJECTED");
        assertThat(detail.path("history").size()).isEqualTo(2);
        assertThat(detail.at("/history/1/note").asText()).isEqualTo("Verified demo evidence.");
    }

    @Test
    void acceptsCleanClaimForReview() throws Exception {
        var response = submit("ITEM|CBC|Blood count|1900", "bill.txt", POLICY, "1900");
        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode detail = json.readTree(response.body());
        assertThat(detail.at("/claim/riskScore").asInt()).isZero();
        assertThat(detail.at("/claim/status").asText()).isEqualTo("PENDING_AUDIT");
        assertThat(detail.at("/audit/analysis/findings").isEmpty()).isTrue();
    }

    @Test
    void rejectsMalformedDocumentsAndUnsupportedFileTypes() throws Exception {
        assertThat(submit("No bill rows", "bill.txt", POLICY, "100").statusCode()).isEqualTo(400);
        assertThat(submit(HIGH_BILL, "bill.png", POLICY, "100").body()).contains("text-based PDF");
        assertThat(submit(HIGH_BILL, "bill.txt", "No policy rows", "100").body()).contains("No tagged clauses");
        assertThat(submit(HIGH_BILL, "bill.txt", POLICY, "-100").statusCode()).isEqualTo(400);
    }

    @Test
    void loadsTextBasedPdf() throws Exception {
        byte[] pdf;
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument();
             var output = new java.io.ByteArrayOutputStream()) {
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            document.addPage(page);
            try (var stream = new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(30, 700);
                stream.showText("ITEM|CBC|Blood count|1900");
                stream.endText();
            }
            document.save(output);
            pdf = output.toByteArray();
        }
        var response = submit(pdf, "bill.pdf", POLICY, "1900");
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(json.readTree(response.body()).at("/claim/risk").asText()).isEqualTo("LOW");
    }

    @Test
    void reviewsSampleInBrowser() {
        assumeTrue(Boolean.getBoolean("browserTests"), "Enable with -DbrowserTests=true.");
        var driver = new EdgeDriver(new EdgeOptions().addArguments("--headless=new", "--window-size=1280,900"));
        try {
            var wait = new WebDriverWait(driver, Duration.ofSeconds(12));
            driver.get(uri("/").toString());
            driver.findElement(By.cssSelector("[data-sample='flagged']")).click();
            wait.until(browser -> browser.findElement(By.id("form-status")).getText().contains("Sample loaded"));
            driver.findElement(By.id("submit")).click();
            wait.until(browser -> browser.findElement(By.id("audit")).getText().contains("Potential exclusion"));
            assertThat(driver.findElement(By.id("audit")).getText()).contains("100 / 100", "Section 4.3");
            driver.findElement(By.cssSelector("#audit textarea")).sendKeys("Reviewed synthetic sample.");
            driver.findElement(By.cssSelector("#audit button[value='REJECTED']")).click();
            wait.until(browser -> browser.findElement(By.id("audit")).getText().contains("Rejected"));
            assertThat(driver.findElement(By.id("audit")).getText()).contains("Reviewed synthetic sample.");
        } finally {
            driver.quit();
        }
    }

    private HttpResponse<String> submit(String bill, String filename, String policy, String amount) throws Exception {
        return submit(bill.getBytes(StandardCharsets.UTF_8), filename, policy, amount);
    }

    private HttpResponse<String> submit(byte[] bill, String filename, String policy, String amount) throws Exception {
        String boundary = "test-" + UUID.randomUUID();
        var body = new java.io.ByteArrayOutputStream();
        for (var field : Map.of("reference", "TEST", "provider", "Demo Hospital", "amount", amount).entrySet()) {
            body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field.getKey()
                    + "\"\r\n\r\n" + field.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
        }
        addFile(body, boundary, "bill", filename, bill);
        addFile(body, boundary, "policy", "policy.txt", policy.getBytes(StandardCharsets.UTF_8));
        body.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return client.send(HttpRequest.newBuilder(uri("/api/claims/submit"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private void addFile(java.io.ByteArrayOutputStream body, String boundary, String field,
                         String filename, byte[] contents) {
        String header = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field
                + "\"; filename=\"" + filename + "\"\r\nContent-Type: application/octet-stream\r\n\r\n";
        body.writeBytes(header.getBytes(StandardCharsets.UTF_8));
        body.writeBytes(contents);
        body.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> decide(long id, String status) throws Exception {
        return client.send(HttpRequest.newBuilder(uri("/api/claims/" + id + "/decision"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                        Map.of("status", status, "note", "Verified demo evidence.")))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
