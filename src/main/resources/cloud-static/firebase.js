// The web app's public Firebase settings (the same project as promptbackups.com).
import { initializeApp } from "https://www.gstatic.com/firebasejs/12.6.0/firebase-app.js";
import { getAuth } from "https://www.gstatic.com/firebasejs/12.6.0/firebase-auth.js";

export const auth = getAuth(initializeApp({
  apiKey: "AIzaSyCY9OtLb2xptDILZT0MAeGliPOou5mu6EE",
  authDomain: "promptbackups.firebaseapp.com",
  projectId: "promptbackups",
  appId: "1:335334825987:web:156801a8f384747db46e36",
}));

export function say(text, bad) {
  const box = document.getElementById("message");
  box.textContent = text;
  box.className = bad ? "bad" : "";
}

/** Shows the links to terms and privacy, once the server has them published. */
export async function showLegalLinks() {
  const info = await fetch("/actuator/info").then((response) => response.json()).catch(() => ({}));
  if (String(info.app?.legal) !== "true") return;
  for (const links of document.querySelectorAll("[data-legal]")) links.hidden = false;
}

export async function call(method, path, body) {
  const response = await fetch(path, {
    method,
    headers: body ? { "Content-Type": "application/json" } : {},
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    throw Object.assign(new Error(problem.detail || "That didn't work. Try again."), { status: response.status });
  }
  return response.status === 204 ? null : response.json();
}
