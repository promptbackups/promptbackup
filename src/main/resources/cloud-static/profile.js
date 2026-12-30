import {
  PhoneAuthProvider, RecaptchaVerifier, linkWithCredential, onAuthStateChanged, signOut, updatePhoneNumber,
} from "https://www.gstatic.com/firebasejs/12.6.0/firebase-auth.js";
import { auth, call, say } from "/firebase.js";

const byId = (id) => document.getElementById(id);

async function attempt(action, tell = say) {
  try {
    await action();
  } catch (error) {
    if (error.status === 401) return location.assign("/signin.html");
    tell(error.code ? "That didn't work (" + error.code.replace("auth/", "") + ")." : error.message, true);
  }
}

const count = (n) => n.toLocaleString("en-IN");
const megabytes = (bytes) => count(Math.ceil(bytes / (1024 * 1024))) + " MB";

const day = (when) => new Date(when).toLocaleDateString(undefined, { dateStyle: "long" });
const rupees = (paise) => "Rs " + (paise / 100).toLocaleString("en-IN");
let shown;

/** A message next to what it is about, so it is seen without scrolling to the top. */
const saysIn = (id) => (text, bad) => {
  const box = byId(id);
  box.textContent = text;
  box.className = bad ? "bad" : "";
};
const planSays = saysIn("plan-message");
const dataSays = saysIn("data-message");

async function loadPlan() {
  const plan = await call("GET", "/api/account/billing");
  showPlan(plan);
  await showPayments(); // past ones stay visible when nothing is on sale
  return plan;
}

async function showPayments() {
  // the plan above must show even when Razorpay can't be reached for the receipts
  let payments;
  try {
    payments = await call("GET", "/api/account/billing/payments");
  } catch {
    byId("payments-part").hidden = false;
    byId("payments").replaceChildren(Object.assign(document.createElement("li"),
      { textContent: "Your payments can't be shown just now." }));
    return;
  }
  byId("payments-part").hidden = payments.length === 0;
  byId("payments").replaceChildren(...payments.map((payment) => {
    const item = document.createElement("li");
    const text = document.createElement("span");
    text.textContent = (payment.paidAt ? day(payment.paidAt) + " · " : "") + rupees(payment.amountPaise);
    item.append(text);
    if (payment.receiptUrl) {
      const receipt = Object.assign(document.createElement("a"),
        { href: payment.receiptUrl, textContent: "Receipt", target: "_blank", rel: "noopener noreferrer" });
      item.append(receipt);
    }
    return item;
  }));
}

function showPlan(plan) {
  shown = plan;
  byId("plan-name").textContent = plan.plan === "pro" ? "Pro" + (plan.period ? ", paid " + plan.period : "") : "Free";
  const limited = plan.chatLimit !== null;
  byId("plan-chats").textContent = limited
    ? count(plan.chats) + " of " + count(plan.chatLimit) + " prompts used, counting Recently deleted"
    : count(plan.chats) + " prompts saved, no limit";
  const meter = byId("plan-meter");
  meter.hidden = !limited;
  if (limited) {
    meter.max = plan.chatLimit;
    // the bar turns to its warning colour near the limit and to its full colour at it
    meter.optimum = 0;
    meter.low = plan.warnAt - 1;
    meter.high = plan.chatLimit - 1;
    meter.value = Math.min(plan.chats, plan.chatLimit);
  }
  const warning = byId("plan-warning");
  warning.hidden = !limited || plan.chats < plan.warnAt;
  warning.textContent = !limited ? "" : plan.chats >= plan.chatLimit
    ? "You have reached the limit: new chats are not saved to the cloud. Nothing is deleted or locked."
    : "You are close to the limit. At " + count(plan.chatLimit) + ", new chats stop being saved to the cloud.";
  byId("plan-storage").textContent = "Storage: " + megabytes(plan.storageBytes) + " of " + megabytes(plan.storageLimit);
  byId("plan-dates").textContent = plan.waiting ? "Waiting for Razorpay to confirm your payment."
    : plan.renewsOn && !plan.paymentFailed ? "Next charge on " + day(plan.renewsOn) + "."
      : plan.endsOn ? "Pro ends on " + day(plan.endsOn) + ". You will not be charged again." : "";
  byId("upgrade").hidden = !plan.canSubscribe || !byId("upgrade-terms").hidden;
  byId("plan-failed").hidden = !plan.paymentFailed;
  byId("plan-failed-text").textContent = plan.plan === "pro"
    ? "Your last payment failed. Pro continues while Razorpay tries again."
    : "Your last payment failed and you are on Free. Your chats are all here.";
  byId("plan-fix").hidden = !plan.fixUrl;
  if (plan.fixUrl) byId("plan-fix").href = plan.fixUrl;
  byId("cancel").hidden = !plan.canCancel;
  byId("upgrade").textContent = plan.endsOn ? "Subscribe again" : "Upgrade to Pro";
  byId("periods").hidden = !plan.yearlyPricePaise;
  if (plan.yearlyPricePaise) {
    const saved = Math.floor(100 - (100 * plan.yearlyPricePaise) / (12 * plan.pricePaise));
    byId("price-monthly").textContent = "Monthly: " + rupees(plan.pricePaise);
    byId("price-yearly").textContent = "Yearly: " + rupees(plan.yearlyPricePaise)
      + (saved > 0 ? " (" + saved + "% less than 12 months)" : "");
  }
  showTermsOf(plan);
  byId("upgrade-includes").textContent = "Any number of prompts and "
    + count(Math.round(plan.proStorageBytes / (1024 ** 3))) + " GB of storage.";
}

const period = () => shown?.yearlyPricePaise && document.querySelector("[name=period]:checked")?.value === "yearly"
  ? "yearly" : "monthly";

/** What the picked period costs and how it ends. */
function showTermsOf(plan) {
  const yearly = period() === "yearly";
  byId("upgrade-price").textContent = (yearly ? rupees(plan.yearlyPricePaise) + " a year" : rupees(plan.pricePaise)
    + " a month") + ", taxes included."
    + (plan.endsOn ? " The first charge is on " + day(plan.endsOn) + ", when your paid time ends." : "");
  byId("upgrade-renews").textContent = "It renews by itself every " + (yearly ? "year" : "month") + " until you cancel.";
  byId("upgrade-cancel").textContent = "Cancel any time here, under Your plan. Pro then stays until the paid "
    + (yearly ? "year" : "month") + " ends.";
}

byId("periods").onchange = () => showTermsOf(shown);

function showTerms(open) {
  byId("upgrade-terms").hidden = !open;
  byId("upgrade").setAttribute("aria-expanded", String(open));
  byId("upgrade").hidden = open || !shown?.canSubscribe;
}

byId("upgrade").onclick = () => { showTerms(true); (shown.yearlyPricePaise
  ? document.querySelector("[name=period]:checked") : byId("pay")).focus(); };
byId("not-now").onclick = () => { showTerms(false); byId("upgrade").focus(); };

byId("cancel").onclick = () => attempt(async () => {
  const keeps = shown.renewsOn && !shown.paymentFailed && !shown.waiting
    ? "Pro stays until " + day(shown.renewsOn) + " and you are not charged again. "
    : "The subscription ends now and you are not charged again. ";
  if (!confirm("Cancel Pro? " + keeps + "No chat is deleted.")) return;
  showPlan(await call("POST", "/api/account/billing/cancel", {}));
  planSays("Cancelled.");
});

/** Razorpay's script is loaded only when someone is about to pay. */
function razorpay() {
  if (window.Razorpay) return Promise.resolve();
  return new Promise((done, failed) => {
    const script = document.createElement("script");
    script.src = "https://checkout.razorpay.com/v1/checkout.js";
    script.onload = done;
    script.onerror = () => failed(new Error("The payment page could not be loaded. Nothing was charged."));
    document.head.append(script);
  });
}

/** Razorpay may take a moment to report the payment: look a few times. */
async function awaitPro() {
  for (let i = 0; i < 6; i++) {
    const plan = await loadPlan();
    if (plan.plan === "pro") return planSays("You are on Pro. Thank you.");
    await new Promise((wait) => setTimeout(wait, 3000));
  }
  planSays("Your payment isn't confirmed yet. This page updates once it is: reload it in a few minutes.");
}

byId("pay").onclick = () => attempt(async () => {
  byId("pay").disabled = true;
  const picked = period(); // what the terms said when the button was pressed
  try {
    await razorpay();
    const checkout = await call("POST", "/api/account/billing/checkout", { period: picked });
    const page = new window.Razorpay({
      key: checkout.keyId,
      subscription_id: checkout.subscriptionId,
      name: "PromptBackup",
      description: "PromptBackup Pro, " + picked,
      prefill: { email: byId("who").textContent },
      handler: (paid) => attempt(async () => {
        showTerms(false);
        planSays("Confirming your payment…");
        const plan = await call("POST", "/api/account/billing/confirm", {
          paymentId: paid.razorpay_payment_id,
          subscriptionId: checkout.subscriptionId,
          signature: paid.razorpay_signature,
        });
        showPlan(plan);
        await awaitPro();
      }),
      modal: { ondismiss: () => planSays("Nothing was charged if you did not finish the payment. You can try again.") },
    });
    page.on("payment.failed", () => planSays("The payment did not go through. You can try again.", true));
    page.open();
  } catch (error) {
    // refused, for one because the account is on Pro by now: show how things stand
    showTerms(false);
    await loadPlan();
    throw error;
  } finally {
    byId("pay").disabled = false;
  }
});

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
      const at = [...byId("tokens").children].indexOf(item);
      await call("DELETE", "/api/account/tokens/" + token.id);
      await load();
      // the button pressed is gone: on to the token now in its place, else to naming a new one
      const left = byId("tokens").querySelectorAll("button");
      (left[Math.min(at, left.length - 1)] ?? byId("token-name")).focus();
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
    // a name of its own, beside the desktop app's "prompt-backup"
    byId("command").textContent = "claude mcp add --transport http --scope user prompt-backup-cloud "
      + location.origin + "/mcp --header \"Authorization: Bearer " + token + "\"";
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
    byId("phone").focus(); // the Verify button went away with its form
    await load();
    say("Number verified.");
  });
};

byId("signout").onclick = () => attempt(async () => {
  await call("DELETE", "/api/session");
  await signOut(auth);
  location.assign("/signin.html");
});

// the link alone can't say why a download didn't start: ask first
byId("download").onclick = (event) => {
  event.preventDefault();
  attempt(async () => {
    await call("GET", "/api/account/export/ready");
    Object.assign(document.createElement("a"), { href: "/api/account/export", download: "" }).click();
    dataSays("Your download is starting. Your browser shows it with your other downloads.");
  }, dataSays);
};

byId("delete").onclick = () => attempt(async () => {
  const typed = prompt("This deletes every chat for good and cancels a Pro subscription. Type DELETE to confirm.");
  if (typed !== "DELETE") {
    dataSays(typed === null ? "Cancelled. Nothing was deleted."
      : "Nothing was deleted: type DELETE, in capital letters, to confirm.", typed !== null);
    return;
  }
  dataSays("Deleting your account…");
  await call("DELETE", "/api/account");
  await signOut(auth);
  location.assign("/signin.html");
}, dataSays);

onAuthStateChanged(auth, () => {});
attempt(load);
attempt(loadPlan);
