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
        "audit.reviewer-api=true", "audit.ai.endpoint=", "audit.ai.key=", "audit.ai.model="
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
    private static final String LOGIN_PASSWORD = "Claim Workflow Test 2026!";
    private AuthTestClient auth;
    private String username;
    private HttpClient client;
    private final JsonMapper json = JsonMapper.builder().build();

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    @LocalServerPort
    int port;

    @org.junit.jupiter.api.BeforeEach
    void signIn() throws Exception {
        auth = new AuthTestClient(port);
        client = auth.http();
        username = "workflow-" + UUID.randomUUID().toString().substring(0, 12);
        assertThat(auth.register(username, LOGIN_PASSWORD, LOGIN_PASSWORD).statusCode()).isEqualTo(201);
        assertThat(auth.login(username, LOGIN_PASSWORD).statusCode()).isEqualTo(302);
    }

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
    void readsOrdinaryTextDocuments() {
        var result = new ClaimAnalyzer().analyze("""
                Complete blood count INR 50,000.00
                Complete blood count INR 50,000.00
                Physiotherapy session: 1100.00
                Grand total INR 101,100.00
                """, """
                Coverage terms
                Complete blood count is covered.
                Section 4.3. Physiotherapy is excluded.
                """, null);
        assertThat(result.score()).isEqualTo(100);
        assertThat(result.items()).hasSize(3);
        assertThat(result.findings()).anyMatch(finding -> finding.evidence().contains("Section 4.3"));
    }

    @Test
    void reviewsSampleInBrowser() {
        assumeTrue(Boolean.getBoolean("browserTests"), "Enable with -DbrowserTests=true.");
        var driver = new EdgeDriver(new EdgeOptions().addArguments("--headless=new", "--window-size=1280,900"));
        try {
            var wait = new WebDriverWait(driver, Duration.ofSeconds(12));
            driver.get(uri("/").toString());
            driver.findElement(By.id("username")).sendKeys(username);
            driver.findElement(By.id("password")).sendKeys(LOGIN_PASSWORD);
            driver.findElement(By.cssSelector("#login-form button[type=submit]")).click();
            wait.until(browser -> browser.findElement(By.id("claim-form")).isDisplayed());
            var samples = java.nio.file.Path.of("src/main/resources/static/samples").toAbsolutePath();
            driver.findElement(By.name("bill")).sendKeys(samples.resolve("flagged-bill.txt").toString());
            driver.findElement(By.name("policy")).sendKeys(samples.resolve("policy.txt").toString());
            driver.findElement(By.id("claim-hospital")).sendKeys("New City Community Hospital");
            driver.findElement(By.id("submit")).click();
            wait.until(browser -> browser.findElement(By.id("report")).getText().contains("Potential exclusion"));
            assertThat(driver.findElement(By.id("report")).getText()).contains("100 / 100", "What to review")
                    .doesNotContain("Source evidence", "Finding status", "Preview AI request");
            var extractedItems = driver.findElement(By.cssSelector(".bill-items"));
            assertThat(extractedItems.getDomAttribute("open")).isNull();
            extractedItems.findElement(By.tagName("summary")).click();
            var charges = extractedItems.findElements(By.cssSelector("tbody tr"));
            assertThat(charges).hasSize(3);
            assertThat(charges.get(0).getText()).contains("Complete blood count", "50,000.00");
            assertThat(charges.get(1).getText()).contains("Complete blood count", "50,000.00");
            assertThat(charges.get(2).getText()).contains("Physiotherapy session", "1,100.00");
            assertThat(driver.findElements(By.linkText("AI settings"))).isEmpty();
            assertThat(driver.findElements(By.partialLinkText("synthetic demo"))).isEmpty();
            driver.findElement(By.linkText("History")).click();
            wait.until(browser -> browser.findElement(By.id("history-table")).isDisplayed());
            assertThat(driver.findElement(By.tagName("main")).getText()).doesNotContain("Add 30 synthetic", "Claims analytics");
            driver.findElement(By.cssSelector("#claim-list a")).click();
            wait.until(browser -> browser.findElement(By.id("report")).getText().contains("Potential exclusion"));
            driver.navigate().to(uri("/").toString());
            var fixtures=java.nio.file.Path.of("src/main/resources/demo/review").toAbsolutePath();
            driver.findElement(By.name("bill")).sendKeys(fixtures.resolve("unbundling-bill.txt").toString());
            wait.until(browser -> "Cedar Bridge Chennai Hospital".equals(
                    browser.findElement(By.id("claim-hospital")).getDomProperty("value")));
            var hospitalInput = driver.findElement(By.id("claim-hospital"));
            hospitalInput.clear();
            hospitalInput.sendKeys("Cedar Bridge Billing Branch");
            driver.findElement(By.name("policy")).sendKeys(fixtures.resolve("unbundling-policy.txt").toString());
            driver.findElement(By.id("submit")).click();
            wait.until(browser -> browser.findElement(By.id("report")).getText().contains("Estimated payable"));
            assertThat(driver.findElement(By.id("report")).getText()).contains("Cedar Bridge Billing Branch", "Possible package unbundling");
            driver.findElement(By.linkText("History")).click();
            wait.until(browser -> browser.findElement(By.id("history-hospital")).isDisplayed());
            wait.until(browser -> browser.findElement(By.id("history-table")).getText().contains("31 Dec 2026"));
            driver.findElement(By.id("history-hospital")).sendKeys("new city");
            driver.findElement(By.cssSelector("#history-filters button[type=submit]")).click();
            wait.until(browser -> browser.getCurrentUrl().contains("hospitalName=new+city"));
            assertThat(driver.findElements(By.cssSelector("#claim-list tr")))
                    .isNotEmpty().allMatch(row -> row.getText().contains("New City Community Hospital"));
            assertThat(driver.findElement(By.id("history-summary")).getText()).contains("Reports by hospital");
            driver.findElement(By.cssSelector("#claim-list .delete-report-button")).click();
            wait.until(browser -> browser.findElement(By.id("delete-report-dialog")).isDisplayed());
            driver.findElement(By.id("cancel-delete")).click();
            assertThat(driver.findElements(By.cssSelector("#claim-list tr"))).hasSize(1);
            driver.findElement(By.cssSelector("#claim-list .delete-report-button")).click();
            driver.findElement(By.id("confirm-delete")).click();
            wait.until(browser -> browser.findElement(By.id("history-status")).getText().contains("was deleted"));
            assertThat(driver.findElements(By.cssSelector("#claim-list tr"))).isEmpty();
            driver.findElement(By.cssSelector("#history-filters button[type=reset]")).click();
            wait.until(browser -> !browser.getCurrentUrl().contains("hospitalName="));
            driver.manage().window().setSize(new org.openqa.selenium.Dimension(420, 900));
            assertThat((Boolean) driver.executeScript("return document.documentElement.scrollWidth <= innerWidth")).isTrue();
        } finally {
            driver.quit();
        }
    }

    @Test
    void reviewsFindingsSimulatesSettlementAndSeedsAnalytics() throws Exception {
        var created=submit(DemoFixtures.fixture("unbundling","bill"),"bill.txt",
                DemoFixtures.fixture("unbundling","policy"),"67600");
        assertThat(created.statusCode()).isEqualTo(201);
        long id=json.readTree(created.body()).at("/claim/id").asLong();
        String route="/api/claims/"+id;
        var review=call("GET",route+"/review",null);
        assertThat(review.statusCode()).isEqualTo(200);
        assertThat(review.body()).contains("Possible package unbundling","Daily quantity exceeds stay","IN_NETWORK");
        var estimate=call("POST",route+"/simulate","{\"coPayPercent\":100}");
        assertThat(estimate.statusCode()).isEqualTo(200);
        assertThat(json.readTree(estimate.body()).path("payable").asDouble()).isZero();
        assertThat(call("POST",route+"/simulate","{\"coPayPercent\":0}").body()).contains("Room rent");
        var changed=call("PATCH",route+"/findings/PACKAGE","{\"status\":\"DISMISSED\",\"note\":\"Verified synthetic package exception.\"}");
        assertThat(changed.statusCode()).isEqualTo(200);
        assertThat(changed.body()).contains("DISMISSED","Verified synthetic package exception.");
        assertThat(call("POST",route+"/timeline","{\"admission\":\"2026-11-15\",\"discharge\":\"2026-11-14\"}").body())
                .contains("Discharge precedes admission");
        assertThat(call("PUT",route+"/timeline","{\"admission\":\"2026-11-15\",\"discharge\":\"2026-11-14\"}").statusCode()).isEqualTo(200);
        assertThat(call("GET",route+"/review",null).body()).contains("2026-11-15","Discharge precedes admission");
        var seed=call("POST","/api/claims/demo/seed","{}");
        assertThat(seed.statusCode()).isEqualTo(200);
        assertThat(json.readTree(seed.body()).path("inserted").asInt()).isEqualTo(30);
        assertThat(json.readTree(call("POST","/api/claims/demo/seed","{}").body()).path("inserted").asInt()).isZero();
        var dashboard=call("GET","/api/claims/analytics?severity=HIGH",null);
        assertThat(dashboard.statusCode()).isEqualTo(200);
        assertThat(dashboard.body()).contains("providers","payableTrend","Cashless network mismatch");
        var publicHistory=call("GET","/api/claims/history?hospital=23&risk=HIGH&from=2026-01-01",null);
        assertThat(publicHistory.statusCode()).isEqualTo(200);
        var filtered=json.readTree(publicHistory.body());
        assertThat(filtered.at("/summary/reportCount").asInt()).isPositive();
        var nameSearch=call("GET","/api/claims/history?hospitalName=lotus+ridge&risk=HIGH",null);
        assertThat(nameSearch.statusCode()).isEqualTo(200);
        assertThat(json.readTree(nameSearch.body()).at("/summary/reportCount").asInt())
                .isEqualTo(filtered.at("/summary/reportCount").asInt());
        var literal=call("GET","/api/claims/history?hospitalName=%25",null);
        assertThat(json.readTree(literal.body()).at("/summary/reportCount").asInt()).isZero();
        for (var entry : filtered.path("reports")) {
            assertThat(entry.path("hospital").asText()).isEqualTo("Lotus Ridge Bengaluru Hospital");
            assertThat(entry.path("risk").asText()).isEqualTo("HIGH");
        }
        assertThat(call("GET","/api/claims/analytics?severity=MEDIUM",null).body()).contains("Possible package unbundling");
        assertThat(call("POST",route+"/ai-summary","{\"confirmed\":false}").statusCode()).isEqualTo(400);
    }

    private HttpResponse<String> call(String method,String path,String body) throws Exception {
        var request=auth.request(path, !method.equals("GET")).header("Content-Type","application/json").method(method,
                body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request,HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void readsCoverageDatesFromPolicyPdfAndShowsThemForOldAndNewReports() throws Exception {
        byte[] pdf;
        try (var doc = new org.apache.pdfbox.pdmodel.PDDocument();
             var out = new java.io.ByteArrayOutputStream()) {
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            doc.addPage(page);
            try (var content = new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(35, 710);
                content.showText("Period of Insurance: From 01/02/2026 to 31 Jan 2027");
                content.newLineAtOffset(0, -18);
                content.showText("CLAUSE|CBC|COVERED|Blood tests are covered.");
                content.endText();
            }
            doc.save(out);
            pdf = out.toByteArray();
        }

        var created = submit("ITEM|CBC|Blood count|1900".getBytes(StandardCharsets.UTF_8), "bill.txt",
                pdf, "policy.pdf", "1900");
        assertThat(created.statusCode()).isEqualTo(201);
        long id = json.readTree(created.body()).at("/claim/id").asLong();
        var path = "/api/claims/history";
        for (int run = 0; run < 2; run++) {
            var response = call("GET", path, null);
            assertThat(response.statusCode()).isEqualTo(200);
            var rows = json.readTree(response.body()).path("reports");
            var claim = java.util.stream.StreamSupport.stream(rows.spliterator(), false)
                    .filter(row -> row.path("id").asLong() == id).findFirst().orElseThrow();
            assertThat(claim.path("policyStart").asText()).isEqualTo("2026-02-01");
            assertThat(claim.path("policyEnd").asText()).isEqualTo("2027-01-31");
            if (run == 0) jdbc.update("DELETE FROM claim_policy_periods WHERE claim_id=?", id);
        }
    }

    @Test
    void leavesUncertainPolicyDatesBlank() {
        var sources = ReviewEngine.sources("Policy", """
                Policy start: 2026-01-01
                Effective date: 2026-02-01
                Expiry date: 2026-12-31
                """);
        var dates = PolicyPeriod.extract(sources);
        assertThat(dates.start()).isNull();
        assertThat(dates.end()).isEqualTo(java.time.LocalDate.parse("2026-12-31"));
        assertThat(PolicyPeriod.extract(ReviewEngine.sources("Bill","Policy start: 2026-01-01")).start()).isNull();
    }

    @Test
    void deletesOneReportAndItsDependentRecords() throws Exception {
        var created=submit(DemoFixtures.fixture("unbundling","bill"),"bill.txt",
                DemoFixtures.fixture("unbundling","policy"),"67600");
        assertThat(created.statusCode()).isEqualTo(201);
        long id=json.readTree(created.body()).at("/claim/id").asLong();
        var retained=submit("ITEM|CBC|Blood count|1900","bill.txt",POLICY,"1900");
        long retainedId=json.readTree(retained.body()).at("/claim/id").asLong();
        String route="/api/claims/"+id;
        assertThat(call("PATCH",route+"/findings/PACKAGE",
                "{\"status\":\"CONFIRMED\",\"note\":\"Verified synthetic bill\"}").statusCode()).isEqualTo(200);
        assertThat(call("PUT",route+"/timeline","{\"admission\":\"2026-10-12\"}").statusCode()).isEqualTo(200);
        jdbc.update("INSERT INTO ai_review_log (claim_id,redacted_fields,character_count,outcome,created_at) VALUES (?,?,?, ?,CURRENT_TIMESTAMP)",
                id,"",20,"COMPLETED");

        assertThat(call("DELETE",route,null).statusCode()).isEqualTo(204);
        assertThat(call("GET",route,null).statusCode()).isEqualTo(404);
        assertThat(call("DELETE",route,null).statusCode()).isEqualTo(404);
        assertThat(call("GET","/api/claims/"+retainedId,null).statusCode()).isEqualTo(200);
        var rows=json.readTree(call("GET","/api/claims/history",null).body()).path("reports");
        assertThat(java.util.stream.StreamSupport.stream(rows.spliterator(),false)
                .map(row->row.path("id").asLong()).toList()).doesNotContain(id).contains(retainedId);
    }

    private HttpResponse<String> submit(String bill, String filename, String policy, String amount) throws Exception {
        return submit(bill.getBytes(StandardCharsets.UTF_8), filename, policy, amount);
    }

    private HttpResponse<String> submit(byte[] bill, String filename, String policy, String amount) throws Exception {
        return submit(bill, filename, policy.getBytes(StandardCharsets.UTF_8), "policy.txt", amount);
    }

    private HttpResponse<String> submit(byte[] bill, String filename, byte[] policy, String policyFilename, String amount) throws Exception {
        String boundary = "test-" + UUID.randomUUID();
        var body = new java.io.ByteArrayOutputStream();
        for (var field : Map.of("reference", "TEST", "provider", "Demo Hospital", "amount", amount).entrySet()) {
            body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field.getKey()
                    + "\"\r\n\r\n" + field.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
        }
        addFile(body, boundary, "bill", filename, bill);
        addFile(body, boundary, "policy", policyFilename, policy);
        body.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return client.send(auth.request("/api/claims/submit", true)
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
        return client.send(auth.request("/api/claims/" + id + "/decision", true)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                        Map.of("status", status, "note", "Verified demo evidence.")))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
