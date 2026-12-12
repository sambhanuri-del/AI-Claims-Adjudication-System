"use strict";

async function claimCheckToken() {
  const response = await fetch("/auth/csrf", { cache: "no-store", credentials: "same-origin" });
  if (!response.ok) throw new Error("Couldn’t start a secure request. Please try again.");
  return response.json();
}

async function claimCheckFetch(url, options = {}) {
  const method = (options.method || "GET").toUpperCase();
  const headers = new Headers(options.headers);
  if (!["GET", "HEAD", "OPTIONS"].includes(method)) {
    const csrf = await claimCheckToken();
    headers.set(csrf.headerName, csrf.token);
  }
  return fetch(url, { ...options, headers, credentials: "same-origin" });
}

function sendAuthForm(form) {
  return claimCheckToken().then(csrf => {
    const token = document.createElement("input");
    token.type = "hidden";
    token.name = csrf.parameterName;
    token.value = csrf.token;
    form.append(token);
    HTMLFormElement.prototype.submit.call(form);
  });
}

function setAuthStatus(form, text, error = false) {
  const region = form.querySelector("[role=status]");
  region.textContent = text;
  region.classList.toggle("error", error);
}

for (const button of document.querySelectorAll("[data-password]")) {
  const input = document.getElementById(button.dataset.password);
  button.addEventListener("click", () => {
    const visible = input.type === "password";
    input.type = visible ? "text" : "password";
    button.textContent = visible ? "Hide" : "Show";
    button.setAttribute("aria-pressed", String(visible));
    const name = input.name === "confirmPassword" ? "confirmation password" : "password";
    button.setAttribute("aria-label", (visible ? "Hide " : "Show ") + name);
  });
}

const loginForm = document.querySelector("#login-form");
if (loginForm) {
  const params = new URLSearchParams(location.search);
  if (params.has("error")) setAuthStatus(loginForm, "The username or password is incorrect.", true);
  else if (params.has("registered")) setAuthStatus(loginForm, "Account created. You can log in now.");
  else if (params.has("logout")) setAuthStatus(loginForm, "You’ve been logged out.");
  else if (params.has("expired")) setAuthStatus(loginForm, "Your session ended. Log in to continue.");
  loginForm.addEventListener("submit", async event => {
    event.preventDefault();
    const button = loginForm.querySelector("button[type=submit]");
    button.disabled = true;
    setAuthStatus(loginForm, "");
    try { await sendAuthForm(loginForm); }
    catch (error) {
      setAuthStatus(loginForm, error.message, true);
      button.disabled = false;
    }
  });
}

const registerForm = document.querySelector("#register-form");
if (registerForm) {
  registerForm.addEventListener("submit", async event => {
    event.preventDefault();
    const button = registerForm.querySelector("button[type=submit]");
    const fields = Object.fromEntries(new FormData(registerForm));
    if (fields.password !== fields.confirmPassword) {
      setAuthStatus(registerForm, "The passwords do not match.", true);
      registerForm.elements.confirmPassword.focus();
      return;
    }
    button.disabled = true;
    setAuthStatus(registerForm, "");
    try {
      const response = await claimCheckFetch("/auth/register", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(fields)
      });
      if (!response.ok) {
        const error = await response.json().catch(() => ({}));
        throw new Error(error.message || "Couldn’t create the account. Please try again.");
      }
      location.replace("/login.html?registered=1");
    } catch (error) {
      setAuthStatus(registerForm, error.message, true);
      button.disabled = false;
    }
  });
}

const logoutForm = document.querySelector("#logout-form");
if (logoutForm) {
  logoutForm.addEventListener("submit", async event => {
    event.preventDefault();
    const button = logoutForm.querySelector("button");
    button.disabled = true;
    setAuthStatus(logoutForm, "");
    try { await sendAuthForm(logoutForm); }
    catch (error) {
      setAuthStatus(logoutForm, error.message, true);
      button.disabled = false;
    }
  });

  // Back/forward navigation must recheck the session after an explicit logout.
  window.addEventListener("pageshow", event => { if (event.persisted) location.reload(); });
}
