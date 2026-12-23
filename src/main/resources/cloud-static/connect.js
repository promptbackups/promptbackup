// "Sign in" on a desktop: the person approves their computer, and the browser takes a one-time code back to it.
import { call, say } from "/firebase.js";

const byId = (id) => document.getElementById(id);
if (location.hash) sessionStorage.setItem("connect", location.hash.slice(1)); // kept over a sign-in
const asked = new URLSearchParams(sessionStorage.getItem("connect") || "");
const port = Number(asked.get("port"));
// only ever back to this computer
const back = "http://" + (asked.get("host") === "localhost" ? "localhost" : "127.0.0.1") + ":" + port;
const name = (asked.get("name") || "").slice(0, 50);

async function attempt(action) {
  try {
    await action();
  } catch (error) {
    if (error.status === 401) return location.assign("/signin.html");
    say(error.message, true);
  }
}

async function show() {
  if (!asked.get("challenge") || !asked.get("state") || !name || !Number.isInteger(port) || port < 1 || port > 65535) {
    return say("Start from Sign in under Backup & restore on your computer.", true);
  }
  const me = await call("GET", "/api/account");
  byId("who").textContent = me.email;
  byId("ask-title").textContent = "Allow the computer “" + name + "” to sync?";
  byId("ask").hidden = false;
}

byId("allow").onclick = () => attempt(async () => {
  byId("allow").disabled = true;
  const { code } = await call("POST", "/api/account/desktop-codes", { challenge: asked.get("challenge"), name });
  sessionStorage.removeItem("connect");
  location.assign(back + "/api/sync/callback?code=" + encodeURIComponent(code) + "&state="
    + encodeURIComponent(asked.get("state")));
});

byId("deny").onclick = () => {
  sessionStorage.removeItem("connect");
  byId("ask").hidden = true;
  say("Nothing was connected. You can close this page.");
};

attempt(show);
