"use strict";

const form = document.querySelector("#claim-form");
const submit = document.querySelector("#submit");
const audit = document.querySelector("#audit-content");
const auditSection = document.querySelector("#audit");
const list = document.querySelector("#claim-list");
const currency = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR" });
const dateTime = new Intl.DateTimeFormat("en-IN", { dateStyle: "medium", timeStyle: "short" });
const labels = { PENDING_AUDIT: "Pending audit", FLAGGED: "Flagged", APPROVED: "Approved", REJECTED: "Rejected",
  HIGH: "High", MEDIUM: "Medium", LOW: "Low" };
let auditRequest = 0;
let listRequest = 0;

function node(tag, value, className) {
  const element = document.createElement(tag);
  if (value !== undefined) element.textContent = value;
  if (className) element.className = className;
  return element;
}

function badge(value) {
  return node("span", labels[value], "badge " + value.toLowerCase());
}

function message(id, value = "", error = false) {
  const element = document.querySelector(id);
  element.textContent = value;
  element.classList.toggle("error", error);
}

async function api(path, options) {
  const response = await fetch("/api/claims" + path, options);
  const payload = await response.json();
  if (!response.ok) throw new Error(payload.message || "Request failed (" + response.status + ").");
  return payload;
}

async function refreshClaims() {
  const request = ++listRequest;
  try {
    const claims = await api("");
    if (request !== listRequest) return;
    message("#list-status");
    const isFinal = claim => ["APPROVED", "REJECTED"].includes(claim.status);
    const completed = claims.filter(isFinal).length;
    document.querySelector("#count").textContent = claims.length;
    document.querySelector("#pending").textContent = claims.length - completed;
    document.querySelector("#high").textContent = claims.filter(claim => claim.risk === "HIGH").length;
    document.querySelector("#completed").textContent = completed;

    list.replaceChildren();
    for (const claim of claims) {
      const row = node("tr");
      const control = node("button", claim.reference, "link");
      control.type = "button";
      control.addEventListener("click", () => openClaim(claim.id));
      for (const value of [control, claim.provider, currency.format(claim.amount), badge(claim.risk), badge(claim.status)]) {
        const cell = node("td");
        cell.append(value);
        row.append(cell);
      }
      list.append(row);
    }
    if (claims.length === 0) showTableMessage("No claims yet. Load a sample to try the audit.");
  } catch (error) {
    if (request !== listRequest) return;
    showTableMessage("Claims are unavailable.");
    message("#list-status", error.message, true);
  }
}

function showTableMessage(text) {
  const row = node("tr");
  const cell = node("td", text);
  cell.colSpan = 5;
  row.append(cell);
  list.replaceChildren(row);
}

async function openClaim(id) {
  const request = ++auditRequest;
  message("#audit-status", "Loading claim…");
  auditSection.scrollIntoView({ block: "nearest" });
  try {
    const detail = await api("/" + id);
    if (request === auditRequest) renderAudit(detail);
  } catch (error) {
    if (request === auditRequest) message("#audit-status", error.message, true);
  }
}

function renderAudit({ claim, audit: { analysis, aiExplanation }, history }) {
  message("#audit-status");
  audit.className = "";
  const score = node("div", undefined, "score");
  score.append(node("strong", claim.riskScore + " / 100"), badge(claim.risk), badge(claim.status));
  audit.replaceChildren(score,
    node("p", claim.reference + " · " + claim.provider, "muted"),
    node("p", "Declared " + currency.format(claim.amount) + " · Bill items " + currency.format(analysis.total), "muted"),
    node("h3", "Findings"));

  const findings = node("ul", undefined, "findings");
  for (const finding of analysis.findings) {
    const item = node("li");
    const header = node("div", undefined, "finding-header");
    header.append(node("strong", finding.type), node("span", "+" + finding.points + " points", "muted"));
    item.append(header, node("p", finding.detail));
    if (finding.evidence) item.append(node("p", finding.evidence, "evidence"));
    findings.append(item);
  }
  audit.append(findings.children.length ? findings : node("p", "No audit findings for this claim.", "muted"));
  if (aiExplanation) audit.append(node("h3", "AI-generated review checklist"), node("p", aiExplanation));

  audit.append(node("h3", "Audit history"));
  const timeline = node("ol", undefined, "timeline");
  for (const entry of history) {
    const item = node("li");
    item.append(badge(entry.status), node("p", entry.note),
      node("time", dateTime.format(new Date(entry.createdAt)), "muted"));
    timeline.append(item);
  }
  audit.append(timeline);
  if (["PENDING_AUDIT", "FLAGGED"].includes(claim.status)) addDecisionForm(claim.id);
}

function addDecisionForm(id) {
  const decision = node("form");
  const label = node("label", "Decision reason");
  const note = node("textarea");
  note.required = true;
  note.maxLength = 500;
  note.rows = 2;
  label.append(note);
  const actions = node("div", undefined, "decision-actions");
  for (const [value, text] of [["APPROVED", "Approve"], ["REJECTED", "Reject"]]) {
    const button = node("button", text, "button " + (value === "APPROVED" ? "primary" : "secondary"));
    button.type = "submit";
    button.value = value;
    actions.append(button);
  }
  decision.append(label, actions);
  audit.append(node("h3", "Record decision"), decision);
  decision.addEventListener("submit", async event => {
    event.preventDefault();
    const request = ++auditRequest;
    for (const button of actions.children) button.disabled = true;
    message("#audit-status", "Saving decision…");
    try {
      const detail = await api("/" + id + "/decision", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ status: event.submitter.value, note: note.value })
      });
      if (request === auditRequest) {
        renderAudit(detail);
        message("#audit-status", "Decision recorded.");
      }
      await refreshClaims();
    } catch (error) {
      if (request === auditRequest) message("#audit-status", error.message, true);
    } finally {
      for (const button of actions.children) button.disabled = false;
    }
  });
}

form.addEventListener("submit", async event => {
  event.preventDefault();
  const request = ++auditRequest;
  submit.disabled = true;
  message("#form-status", "Analyzing documents…");
  try {
    const detail = await api("/submit", { method: "POST", body: new FormData(form) });
    if (request === auditRequest) {
      renderAudit(detail);
      auditSection.scrollIntoView({ block: "nearest" });
    }
    message("#form-status", "Audit saved for " + detail.claim.reference + ".");
    form.reset();
    await refreshClaims();
  } catch (error) {
    message("#form-status", error.message, true);
  } finally {
    submit.disabled = false;
  }
});

async function loadFile(filename, input) {
  const response = await fetch("/samples/" + filename);
  if (!response.ok) throw new Error("Could not load the sample document.");
  const file = new File([await response.blob()], filename, { type: "text/plain" });
  const transfer = new DataTransfer();
  transfer.items.add(file);
  input.files = transfer.files;
}

for (const button of document.querySelectorAll("[data-sample]")) {
  button.addEventListener("click", async () => {
    const sample = button.dataset.sample;
    try {
      await Promise.all([loadFile(sample + "-bill.txt", form.elements.bill),
        loadFile("policy.txt", form.elements.policy)]);
      form.elements.reference.value = "DEMO-" + Date.now().toString().slice(-7);
      form.elements.provider.value = "Aster Grove Demo Hospital";
      form.elements.amount.value = sample === "flagged" ? "101100.00" : "3100.00";
      message("#form-status", "Sample loaded. Run the preliminary audit to continue.");
    } catch (error) {
      message("#form-status", error.message, true);
    }
  });
}

api("/configuration").then(({ aiEnabled }) => {
  document.querySelector("#ai-option").hidden = !aiEnabled;
}).catch(() => {});
refreshClaims();
