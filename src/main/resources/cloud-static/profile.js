import {
  PhoneAuthProvider, RecaptchaVerifier, linkWithCredential, onAuthStateChanged, signOut, updatePhoneNumber,
} from "https://www.gstatic.com/firebasejs/12.6.0/firebase-auth.js";
import { auth, call, say } from "/firebase.js";

const byId = (id) => document.getElementById(id);

async function attempt(action) {
  try {
    await action();
  } catch (error) {
    if (error.status === 401) return location.assign("/signin.html");
    say(error.code ? "That didn't work (" + error.code.replace("auth/", "") + ")." : error.message, true);
  }
}

const count = (n) => n.toLocaleString("en-IN");
const megabytes = (bytes) => count(Math.ceil(bytes / (1024 * 1024))) + " MB";

async function loadPlan() {
  const plan = await call("GET", "/api/account/billing");
  byId("plan-name").textContent = plan.plan === "pro" ? "Pro" : "Free";
  const limited = plan.chatLimit !== null;
  byId("plan-chats").textContent = limited
    ? count(plan.chats) + " of " + count(plan.chatLimit) + " prompts used"
    : count(plan.chats) + " prompts saved, no limit";
  const meter = byId("plan-meter");
  meter.hidden = !limited;
  if (limited) {
    meter.max = plan.chatLimit;
    meter.value = Math.min(plan.chats, plan.chatLimit);
  }
  const warning = byId("plan-warning");
  warning.hidden = !limited || plan.chats < plan.warnAt;
  warning.textContent = !limited ? "" : plan.chats >= plan.chatLimit
    ? "You have reached the limit: new chats are not saved to the cloud. Nothing is deleted or locked."
    : "You are close to the limit. At " + count(plan.chatLimit) + ", new chats stop being saved to the cloud.";
  byId("plan-storage").textContent = "Storage: " + megabytes(plan.storageBytes) + " of " + megabytes(plan.storageLimit);
}

async function load() {
  const me = await call("GET", "/api/account");
  byId("who").textContent = me.email;
  byId("phone-now").textContent = me.phone ? "Verified: " + me.phone : "Not added.";
  byId("tokens").replaceChildren(...me.tokens.map((token) => {
    const item = document.createElement("li");
    const text = document.createElement("span");
    const used = token.lastUsedAt ? "last used " + new Date(token.lastUsedAt).toLocaleDateString() : "never used";
    text.textContent = token.name + " · " + used;
    const revoke = document.createElement("button");
    revoke.type = "button";
    revoke.className = "danger";
    revoke.textContent = "Revoke";
    revoke.setAttribute("aria-label", "Revoke " + token.name);
    revoke.onclick = () => attempt(async () => {
      if (!confirm("Revoke " + token.name + "? Tools using it stop working.")) return;
      await call("DELETE", "/api/account/tokens/" + token.id);
      await load();
      say("Token revoked.");
    });
    item.append(text, revoke);
    return item;
  }));
}

byId("token-form").onsubmit = (event) => {
  event.preventDefault();
  attempt(async () => {
    const { token } = await call("POST", "/api/account/tokens", { name: byId("token-name").value });
    byId("command").textContent = "claude mcp add --transport http --scope user prompt-backup " + location.origin
      + "/mcp --header \"Authorization: Bearer " + token + "\"";
    byId("made").hidden = false;
    byId("command").focus();
    await load();
    say("Token created.");
  });
};

byId("copy").onclick = () => attempt(async () => {
  await navigator.clipboard.writeText(byId("command").textContent);
  say("Copied.");
});

let verifier;
let verification;
byId("phone-form").onsubmit = (event) => {
  event.preventDefault();
  attempt(async () => {
    if (!auth.currentUser) return location.assign("/signin.html");
    verifier ??= new RecaptchaVerifier(auth, "recaptcha", { size: "invisible" });
    verification = await new PhoneAuthProvider(auth).verifyPhoneNumber(byId("phone").value, verifier);
    byId("code-form").hidden = false;
    byId("code").focus();
    say("Code sent.");
  });
};

byId("code-form").onsubmit = (event) => {
  event.preventDefault();
  attempt(async () => {
    const credential = PhoneAuthProvider.credential(verification, byId("code").value);
    const user = auth.currentUser;
    if (user.phoneNumber) await updatePhoneNumber(user, credential);
    else await linkWithCredential(user, credential);
    await call("PUT", "/api/account/phone", { idToken: await user.getIdToken(true) });
    byId("code-form").hidden = true;
    await load();
    say("Number verified.");
  });
};

byId("signout").onclick = () => attempt(async () => {
  await call("DELETE", "/api/session");
  await signOut(auth);
  location.assign("/signin.html");
});

byId("delete").onclick = () => attempt(async () => {
  if (prompt("This deletes every chat for good. Type DELETE to confirm.") !== "DELETE") return;
  await call("DELETE", "/api/account");
  await signOut(auth);
  location.assign("/signin.html");
});

onAuthStateChanged(auth, () => {});
attempt(load);
attempt(loadPlan);
