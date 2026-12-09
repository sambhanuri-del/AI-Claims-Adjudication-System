# Healthcare Claims Adjudication & Fraud Audit

A Java full-stack capstone for the Next Gen EY Employability Program. It screens synthetic healthcare claims, surfaces the evidence behind risk findings, and records a human review decision. The UI runs from the same Spring Boot application as the REST API.

## Run the demo

On Windows, double-click `Start Claims Audit.cmd`. The launcher starts the app in the background and opens the dashboard. Double-click it again to reopen the dashboard if the app is already running.

Install JDK 21 or later and Maven 3.6.3 or later. From the project directory, run:

```powershell
mvn spring-boot:run
```

Open [the local review console](http://127.0.0.1:8080). The default profile stores records in an embedded H2 database under `data/`, so you can present without a database server or AI key. To run a packaged build, use `mvn package` and then `java -jar target/claims-audit-1.0.0.jar`.

### Presentation walkthrough

1. Select **Load flagged sample**, then **Run preliminary audit**.
2. The ₹101,100 bill scores **100/100 (High)**. Show the repeated CBC charge, both synthetic price outliers, and the physiotherapy exclusion with the Section 4.3 excerpt.
3. Enter a decision reason, such as “Verified the duplicate charge and Section 4.3 exclusion,” and select **Reject**. Show the updated status and both entries in the audit history.
4. Run the **clean sample**. The ₹3,100 bill scores **0/100 (Low)** and enters **Pending audit**. Record an approval to show the other review path.
5. Reopen a claim from **Recent claims** to retrieve its saved findings and decision.

## Stack and architecture

HTML5, CSS3, and vanilla JavaScript (ES6+) provide the dashboard. The Fetch API calls Spring Boot REST endpoints. Java handles validation, PDFBox text extraction, price modelling, and policy clause matching. Spring Data JPA, Hibernate, and JDBC persist claims and audit logs using the SQL schema in `src/main/resources/schema.sql`. MySQL is available through the `mysql` profile. Maven builds the app, JUnit verifies the API workflow, and Selenium exercises the web interface.

### MySQL profile

Create an empty MySQL database using a user with permission to create tables and read/write rows:

```sql
CREATE DATABASE claims_audit CHARACTER SET utf8mb4;
```

Set the connection details in PowerShell and run:

```powershell
$env:SPRING_PROFILES_ACTIVE = 'mysql'
$env:MYSQL_USER = 'your_mysql_user'
$env:MYSQL_PASSWORD = 'your_mysql_password'
mvn spring-boot:run
```

`MYSQL_URL` defaults to `jdbc:mysql://localhost:3306/claims_audit`. The application initializes and validates the two tables at startup.

## Documents and scoring

Use UTF-8 TXT or text-based PDF, up to 2 MB and 30 PDF pages per document. Each item or clause must occupy one extracted text line in the formats below. Example documents are available in [the samples directory](src/main/resources/static/samples).

```text
ITEM|CBC|Complete blood count|1900
CLAUSE|CBC|COVERED|Section 2.1. Diagnostic blood tests are covered.
```

Policy tags are `COVERED`, `EXCLUDED`, and `CONDITIONAL`. The pipeline matches tagged procedure codes, so arbitrary bills, untagged policies, and scanned PDFs need additional extraction or OCR. Each price model fits a mean and standard deviation to a small synthetic baseline for CBC, XRAY, or PHYSIO. A billed price above the mean plus three standard deviations receives an outlier finding. The sample baselines illustrate the method and cannot estimate actual market prices or fraud likelihood.

| Finding | Points |
|---|---:|
| Repeat of the same procedure code and item amount | 25 |
| Price exceeds its synthetic threshold | 30 |
| Tagged policy exclusion | 40 |
| Policy condition requires verification | 20 |
| No matching policy clause | 15 |
| Declared total and item sum differ | 25 |

The sum is capped at 100. Scores 0–29 are Low, 30–59 Medium, and 60–100 High. Medium and High claims start as Flagged. The reviewer supplies a reason and makes the final approval or rejection. The demo uses loopback access and synthetic records. It has no user authentication or reviewer identity tracking.

### Optional AI checklist

Set `AUDIT_AI_ENDPOINT` to a full HTTPS chat-completions-compatible endpoint, together with `AUDIT_AI_KEY` and `AUDIT_AI_MODEL`. Restart the application and opt in using the checkbox on each submission. The integration sends only the names of detected finding categories. The local analyzer produces the policy excerpts, numerical scores, and risk findings. The generated checklist is supplemental and the audit completes if the provider is unavailable.

## API and tests

| Method and path | Purpose |
|---|---|
| `POST /api/claims/submit` | Submit `reference`, `provider`, `amount`, `bill`, and `policy` as multipart fields. Optional `useAi=true` requests a checklist. |
| `GET /api/claims` | List the latest 100 claims. |
| `GET /api/claims/{id}` | Retrieve findings, score, and history. |
| `POST /api/claims/{id}/decision` | Record a final decision with JSON fields `status` (`APPROVED` or `REJECTED`) and `note`. |
| `GET /api/claims/configuration` | Report whether the optional AI integration is configured. |

Run the API tests with `mvn test`. To also run the Selenium test, install Microsoft Edge and run `mvn test "-DbrowserTests=true"`. Selenium Manager resolves the matching driver if it is not on PATH.
