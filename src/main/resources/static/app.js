"use strict";

const form = document.querySelector("#claim-form");
const report = document.querySelector("#report");
const historyStatus = document.querySelector("#history-status");
const currency = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR" });
const dateTime = new Intl.DateTimeFormat("en-IN", { dateStyle: "medium", timeStyle: "short" });
const riskLabels = { LOW: "Low risk", MEDIUM: "Medium risk", HIGH: "High risk" };

function node(tag, text, className) {
  const element = document.createElement(tag);
  if (text !== undefined) element.textContent = text;
  if (className) element.className = className;
  return element;
}

function riskBadge(risk) {
  return node("span", riskLabels[risk], "badge " + risk.toLowerCase());
}

function message(element, text = "", error = false) {
  element.textContent = text;
  element.classList.toggle("error", error);
}

async function api(path, options) {
  let response;
  try {
    response = await claimCheckFetch("/api/claims" + path, options);
  } catch {
    throw new Error("Couldn’t reach Claims Audit. Check that the Spring Boot app is running and reopen its website.");
  }

  if (response.status === 401) {
    location.replace("/login.html?expired=1");
    throw new Error("Your session ended. Log in again to continue.");
  }
  if (response.status === 204) return null;

  const type = response.headers.get("content-type") || "";
  if (!type.includes("json") || response.status === 405) {
    throw new Error("The Claims Audit API is unavailable here. Open the site served by Spring Boot, or check that the hosted service is running.");
  }

  let data;
  try {
    data = await response.json();
  } catch {
    throw new Error("The server returned an unreadable response. Please try again.");
  }

  if (response.status === 413) throw new Error("Each file must be 2 MB or smaller.");
  if (response.status === 404 && path === "/submit") {
    throw new Error("The analysis API is unavailable. Open the website served by Spring Boot.");
  }
  if (!response.ok) {
    throw new Error(data.message || data.detail || "The server couldn’t complete the request. Please try again.");
  }
  return data;
}

function addFinding(list, title, description, count = 1) {
  const item = node("li", undefined, "result-item");
  item.append(node("strong", title + (count > 1 ? " · " + count + " items" : "")));
  for (const detail of description) item.append(node("p", detail, "muted"));
  list.append(item);
}

function addAiExplanation(container, claimId) {
  const section = node("section", undefined, "ai-explanation");
  const heading = node("h3", "AI explanation");
  const note = node("p", "Generate a plain-language explanation. Only finding categories are shared with the AI provider.", "muted");
  const button = node("button", "Generate explanation");
  const status = node("p");
  status.setAttribute("role", "status");
  button.type = "button";
  button.addEventListener("click", async () => {
    button.disabled = true;
    message(status, "Generating an explanation…");
    try {
      const response = await api("/" + encodeURIComponent(claimId) + "/ai-summary", {
        method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ confirmed: true })
      });
      if (response.status === "COMPLETED") {
        message(status, response.summary);
        button.hidden = true;
      } else {
        message(status, response.status === "NO_FINDINGS" ? "There are no findings to explain."
          : "The explanation is temporarily unavailable. Your report is ready above.");
      }
    } catch {
      message(status, "The explanation is temporarily unavailable. Your report is ready above.", true);
    } finally {
      button.disabled = false;
    }
  });
  section.append(heading, note, button, status);
  container.append(section);
}

function extractedBillItems(items) {
  const disclosure = node("details", undefined, "bill-items");
  disclosure.append(node("summary", "View extracted bill items (" + items.length + ")"));
  const table = node("table");
  table.setAttribute("aria-label", "Charges extracted from the uploaded bill");
  const head = node("thead");
  const headings = node("tr");
  for (const label of ["Bill item", "Amount"]) {
    const column = node("th", label);
    column.scope = "col";
    headings.append(column);
  }
  head.append(headings);
  const body = node("tbody");
  for (const item of items) {
    const row = node("tr");
    row.append(node("td", item.description), node("td", currency.format(item.amount)));
    body.append(row);
  }
  table.append(head, body);
  disclosure.append(node("p", "Compare these charges with the original bill.", "muted"), table);
  return disclosure;
}

async function renderReport({ claim, audit: { analysis } }) {
  const heading = node("div", undefined, "report-heading");
  heading.append(node("h2", "Claim results"), riskBadge(claim.risk));
  const reportLabel = [claim.reference, dateTime.format(new Date(claim.createdAt))];
  if (claim.provider && claim.provider !== "Uploaded bill") reportLabel.push(claim.provider);
  report.replaceChildren(heading, node("p", reportLabel.join(" · "), "muted"));
  const summary = node("div", undefined, "summary");
  summary.append(node("strong", claim.riskScore + " / 100"), node("span", "Risk score"),
    node("strong", currency.format(analysis.total)), node("span", "Total charges found"));
  report.append(summary);
  if (form && analysis.items?.length) report.append(extractedBillItems(analysis.items));

  const findingsPanel = node("section", undefined, "result-intro");
  findingsPanel.append(node("h3", "What to review"));
  const list = node("ul", undefined, "result-list");
  const empty = node("p", "The available checks found no issues.");
  const entries = analysis.findings.filter(finding => finding.points > 0);
  for (const finding of entries) addFinding(list, finding.type, [finding.detail]);
  empty.hidden = entries.length > 0;
  findingsPanel.append(empty, list);
  const context = node("div");
  report.append(context, findingsPanel, node("p", "A flag means an item needs checking. Contact your insurer to confirm coverage or payment.", "muted"));
  report.hidden = false;
  report.focus();

  try {
    const overview = await api("/" + encodeURIComponent(claim.id) + "/overview");
    if (!findingsPanel.isConnected) return;
    if (overview.findings) {
      list.replaceChildren();
      empty.hidden = overview.findings.length > 0;
      for (const finding of overview.findings) addFinding(list, finding.title, finding.explanations, finding.count);
    }
    const facts = node("div", undefined, "result-meta");
    if (overview.hospital) {
      const hospital = node("div");
      hospital.append(node("span", overview.networkStatus === "IN_NETWORK" ? "In network · sample directory" : "Outside network · sample directory"),
        node("strong", overview.hospital));
      facts.append(hospital);
    }
    if (overview.estimatedPayable !== null) {
      const estimate = node("div");
      estimate.append(node("span", "Estimated payable"), node("strong", currency.format(overview.estimatedPayable)));
      facts.append(estimate);
    }
    if (facts.children.length) context.append(facts);
    if (overview.aiAvailable) addAiExplanation(findingPanel, claim.id);
  } catch {
    // Earlier reports can still display their saved findings if the overview is unavailable.
  }
}

if (form) {
  const hospital = form.elements.provider;
  const hospitalStatus = document.querySelector("#hospital-name-status");
  let lookup = 0;
  let editedHospital = false;
  let previousBill;
  hospital.addEventListener("input", () => {
    editedHospital = true;
    message(hospitalStatus);
  });
  form.elements.bill.addEventListener("change", async () => {
    const request = ++lookup;
    const file = form.elements.bill.files[0];
    if (previousBill && file !== previousBill) editedHospital = false;
    previousBill = file;
    if (!editedHospital) hospital.value = "";
    message(hospitalStatus);
    if (!file || editedHospital || !/\.(pdf|txt)$/i.test(file.name) || file.size > 2 * 1024 * 1024) return;
    const payload = new FormData();
    payload.set("bill", file);
    try {
      const result = await api("/bill-hospital", { method: "POST", body: payload });
      if (request !== lookup || editedHospital) return;
      if (result.hospital) {
        hospital.value = result.hospital;
        message(hospitalStatus, "Read from the bill. You can edit it.");
      } else {
        message(hospitalStatus, "Hospital name not found. You can enter it here.");
      }
    } catch {
      if (request === lookup && !editedHospital) message(hospitalStatus, "You can enter the hospital name here.");
    }
  });
  const submit = document.querySelector("#submit");
  const status = document.querySelector("#form-status");
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const files = [form.elements.bill.files[0], form.elements.policy.files[0]];
    if (files.some(file => !file || !/\.(pdf|txt)$/i.test(file.name))) {
      message(status, "Choose a PDF or TXT file for each document.", true);
      return;
    }
    if (files.some(file => file.size > 2 * 1024 * 1024)) {
      message(status, "Each file must be 2 MB or smaller.", true);
      return;
    }

    const payload = new FormData(form);
    report.hidden = true;
    submit.disabled = true;
    message(status, "Analyzing your documents…");
    try {
      const detail = await api("/submit", { method: "POST", body: payload });
      message(status, "Analysis saved to History.");
      renderReport(detail);
    } catch (error) {
      message(status, error.message, true);
    } finally {
      submit.disabled = false;
    }
  });
}

function historyBars(title, rows) {
  const section = node("section", undefined, "history-chart");
  section.append(node("h3", title));
  if (!rows.length) section.append(node("p", "No matching data.", "muted"));
  const max = Math.max(1, ...rows.map(row => row[1]));
  for (const [label, count] of rows) {
    const row = node("div", undefined, "history-chart-row");
    const track = node("div", undefined, "history-chart-track");
    track.setAttribute("aria-hidden", "true");
    const fill = node("span");
    fill.style.width = (count / max * 100) + "%";
    track.append(fill);
    row.append(node("span", label), track, node("strong", String(count)));
    section.append(row);
  }
  return section;
}

function renderHistorySummary(summary) {
  const panel = document.querySelector("#history-summary");
  panel.hidden = !summary.reportCount;
  panel.replaceChildren(node("h2", "Report summary"));
  if (panel.hidden) return;
  const charts = node("div", undefined, "history-charts");
  const counts = Object.fromEntries(summary.riskLevels.map(level => [level.label, level.count]));
  charts.append(
    historyBars("Claims by risk level", Object.entries(riskLabels).map(([key, label]) => [label, counts[key] || 0])),
    historyBars("Most common findings", summary.findings.slice(0, 6).map(item => [item.label, item.count])),
    historyBars("Flagged claims by date", summary.flaggedTrend.slice(-7).map(item => [item.label, item.count])),
    historyBars("Reports by hospital", summary.hospitals.slice(0, 6).map(item => [item.name, item.reports]))
  );
  if (summary.payableTrend.length) {
    const estimates = node("section", undefined, "history-chart");
    estimates.append(node("h3", "Average billed and estimated payable"));
    for (const point of summary.payableTrend.slice(-5)) {
      estimates.append(node("p", point.label + " · Billed " + currency.format(point.billed) +
        " · Estimated payable " + currency.format(point.payable), "muted"));
    }
    charts.append(estimates);
  }
  panel.append(charts);
}

const policyDate = new Intl.DateTimeFormat("en-IN", { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" });

function policyPeriod(claim) {
  const format = value => policyDate.format(new Date(value + "T00:00:00Z"));
  if (claim.policyStart && claim.policyEnd) {
    return format(claim.policyStart) + " to " + format(claim.policyEnd);
  }
  if (claim.policyStart) return "From " + format(claim.policyStart) + " · End unknown";
  if (claim.policyEnd) return "Until " + format(claim.policyEnd) + " · Start unknown";
  return "Could not determine";
}

function configureReportDeletion(onDeleted) {
  const dialog = document.querySelector("#delete-report-dialog");
  const form = document.querySelector("#delete-report-form");
  const confirm = document.querySelector("#confirm-delete");
  const cancel = document.querySelector("#cancel-delete");
  const errorMessage = document.querySelector("#delete-report-error");
  let selectedReport;
  cancel.addEventListener("click", () => dialog.close());
  dialog.addEventListener("cancel", event => {
    if (confirm.disabled) event.preventDefault();
  });
  form.addEventListener("submit", async event => {
    event.preventDefault();
    confirm.disabled = true;
    cancel.disabled = true;
    message(errorMessage);
    try {
      await api("/" + encodeURIComponent(selectedReport.id), { method: "DELETE" });
      dialog.close();
      await onDeleted("Report " + selectedReport.reference + " was deleted.");
    } catch (error) {
      message(errorMessage, error.message, true);
    } finally {
      confirm.disabled = false;
      cancel.disabled = false;
    }
  });

  return claim => {
    selectedReport = claim;
    document.querySelector("#delete-report-description").textContent =
      "Report " + claim.reference + " and its saved analysis will be permanently removed.";
    message(errorMessage);
    dialog.showModal();
  };
}

async function showHistory() {
  const params = new URLSearchParams(location.search);
  const id = params.get("report");
  if (id) {
    message(historyStatus, "Loading…");
    try {
      const detail = await api("/" + encodeURIComponent(id));
      message(historyStatus);
      params.delete("report");
      const back = node("a", "← All reports", "back");
      back.href = "/history.html" + (params.size ? "?" + params : "");
      report.before(back);
      await renderReport(detail);
    } catch (error) { message(historyStatus, error.message, true); }
    return;
  }

  const controls = document.querySelector("#history-filters");
  const names = ["hospitalName", "from", "to", "risk"];
  for (const name of names) controls.elements[name].value = params.get(name) || "";
  document.querySelector("#history-list").hidden = false;
  let request = 0;

  const confirmReportDeletion = configureReportDeletion(loadHistory);

  async function loadHistory(successMessage = "") {
    const version = ++request;
    const filters = new URLSearchParams();
    for (const [key, value] of new FormData(controls)) if (value.trim()) filters.set(key, value.trim());
    const query = filters.size ? "?" + filters : "";
    message(historyStatus, "Loading reports…");
    try {
      const { reports, summary } = await api("/history" + query);
      if (version !== request) return;
      history.replaceState(null, "", "/history.html" + query);
      message(historyStatus, successMessage);
      document.querySelector("#result-count").textContent = summary.reportCount
        ? (reports.length < summary.reportCount ? "Showing " + reports.length + " of " : "") + summary.reportCount + " reports"
        : filters.size ? "No reports match these filters." : "No reports yet. Analyze a claim to get started.";
      document.querySelector("#history-table").hidden = reports.length === 0;
      const list = document.querySelector("#claim-list");
      list.replaceChildren();
      for (const claim of reports) {
        const row = node("tr");
        const link = node("a", claim.reference);
        const reportParams = new URLSearchParams(filters);
        reportParams.set("report", claim.id);
        link.href = "/history.html?" + reportParams;
        const remove = node("button", "Delete", "delete-report-button");
        remove.type = "button";
        remove.setAttribute("aria-label", "Delete report " + claim.reference);
        remove.addEventListener("click", () => confirmReportDeletion(claim));
        for (const value of [link, claim.hospital || "Unknown hospital", policyPeriod(claim), dateTime.format(new Date(claim.createdAt)),
          currency.format(claim.amount), riskBadge(claim.risk), remove]) {
          const cell = node("td");
          cell.append(value);
          row.append(cell);
        }
        list.append(row);
      }
      renderHistorySummary(summary);
    } catch (error) {
      if (version === request) message(historyStatus, error.message, true);
    }
  }

  controls.addEventListener("submit", event => {
    event.preventDefault();
    loadHistory();
  });
  controls.addEventListener("reset", event => {
    event.preventDefault();
    for (const name of names) controls.elements[name].value = "";
    loadHistory();
  });
  await loadHistory();
}

if (historyStatus) showHistory();