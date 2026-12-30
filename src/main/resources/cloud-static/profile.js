import {
  PhoneAuthProvider, RecaptchaVerifier, linkWithCredential, onAuthStateChanged, signOut, updatePhoneNumber,
} from "https://www.gstatic.com/firebasejs/12.6.0/firebase-auth.js";
import { auth, call, say } from "/firebase.js";
import { CONNECT_TOOLS, connectGuide } from "/connect-tools.js";
import { connectSteps } from "/tool-guide.js";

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
    if (payment.id) {
      // our own page; the number is after the #, so it reaches no server log
      const receipt = Object.assign(document.createElement("a"),
        { href: "/receipt.html#" + encodeURIComponent(payment.id), textContent: "Receipt", target: "_blank", rel: "noopener" });
      if (payment.paidAt) receipt.setAttribute("aria-label", "Receipt for " + day(payment.paidAt));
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
  const stored = byId("storage-meter");
  stored.hidden = !(plan.storageLimit > 0);
  if (!stored.hidden) {
    stored.max = plan.storageLimit;
    stored.optimum = 0;
    stored.low = plan.storageLimit * 0.9;
    stored.high = plan.storageLimit - 1;
    stored.value = Math.min(plan.storageBytes, plan.storageLimit);
  }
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
  byId("plan-storage").textContent = megabytes(plan.storageBytes) + " of " + megabytes(plan.storageLimit) + " storage used";
  byId("plan-dates").textContent = plan.waiting ? "Waiting for Razorpay to confirm your payment."
    : plan.renewsOn && !plan.paymentFailed ? "Next charge on " + day(plan.renewsOn) + "."
      : plan.endsOn ? "Pro ends on " + day(plan.endsOn) + ". You will not be charged again." : "";
  byId("plan-failed").hidden = !plan.paymentFailed;
  byId("plan-failed-text").textContent = plan.plan === "pro"
    ? "Your last payment failed. Pro continues while Razorpay tries again."
    : "Your last payment failed and you are on Free. Your chats are all here.";
  byId("plan-fix").hidden = !plan.fixUrl;
  if (plan.fixUrl) byId("plan-fix").href = plan.fixUrl;
  byId("cancel").hidden = !plan.canCancel;
  showCards(plan);
  if (!plan.canSubscribe) showTerms(null);
  else if (picked) showTermsOf(plan);
}

/** The plans side by side: what each holds, which one this account has, and a button on those it can take. */
function showCards(plan) {
  byId("plans").hidden = false;
  byId("free-chats").textContent = plan.freeChatLimit === null ? "Any number of prompts for now"
    : count(plan.freeChatLimit) + " prompts with their answers";
  byId("free-storage").textContent = (plan.freeStorageBytes > 0 ? megabytes(plan.freeStorageBytes) : "Any amount") + " of storage";
  for (const item of document.querySelectorAll(".pro-storage")) {
    item.textContent = count(Math.round(plan.proStorageBytes / (1024 ** 3))) + " GB of storage";
  }
  byId("price-monthly").textContent = rupees(plan.pricePaise);
  if (plan.yearlyPricePaise) {
    const saved = 12 * plan.pricePaise - plan.yearlyPricePaise;
    byId("price-yearly").textContent = rupees(plan.yearlyPricePaise);
    byId("per-yearly").textContent = "About " + rupees(Math.round(plan.yearlyPricePaise / 1200) * 100)
      + " a month, taxes included";
    byId("yearly-saves").hidden = saved <= 0;
    byId("yearly-saves").textContent = "Costs " + rupees(saved) + " less than 12 monthly payments";
  }
  const mine = plan.plan === "pro" ? plan.period ?? "monthly" : "free";
  byId("card-yearly").hidden = !plan.yearlyPricePaise;
  for (const name of ["free", "monthly", "yearly"]) {
    const card = byId("card-" + name);
    const own = name === mine;
    card.classList.toggle("mine", own);
    const yours = card.querySelector(".yours");
    yours.hidden = !own;
    yours.textContent = own && plan.endsOn ? "Your plan until " + day(plan.endsOn) : "Your plan";
    const buy = card.querySelector(".buy");
    if (!buy) continue;
    buy.hidden = !plan.canSubscribe;
    buy.textContent = plan.endsOn ? "Subscribe again" : "Upgrade to Pro";
    buy.setAttribute("aria-label", buy.textContent + ", " + name);
    const note = card.querySelector(".note");
    note.textContent = !plan.billing ? "Not on sale yet"
      : plan.plan === "pro" && plan.canCancel && !plan.paymentFailed && !own
        ? "To change to " + name + ", cancel Pro and subscribe again. The first charge comes when your paid time ends."
        : "";
    note.hidden = !note.textContent;
  }
}

let picked = null; // the period whose terms are open: monthly, yearly, or null

/** What the picked period costs and how it ends. */
function showTermsOf(plan) {
  const yearly = picked === "yearly";
  byId("terms-title").textContent = "Pro, paid " + picked;
  byId("upgrade-price").textContent = (yearly ? rupees(plan.yearlyPricePaise) + " a year" : rupees(plan.pricePaise)
    + " a month") + ", taxes included."
    + (plan.endsOn ? " The first charge is on " + day(plan.endsOn) + ", when your paid time ends." : "");
  byId("upgrade-renews").textContent = "It renews by itself every " + (yearly ? "year" : "month") + " until you cancel.";
  byId("upgrade-cancel").textContent = "Cancel any time here, under Your plan. Pro then stays until the paid "
    + (yearly ? "year" : "month") + " ends.";
}

function showTerms(period) {
  picked = period;
  byId("upgrade-terms").hidden = !period;
  for (const buy of document.querySelectorAll(".buy")) {
    buy.setAttribute("aria-expanded", String(buy.dataset.period === period));
  }
  if (period) showTermsOf(shown);
}

for (const buy of document.querySelectorAll(".buy")) {
  buy.onclick = () => {
    showTerms(buy.dataset.period);
    byId("terms-title").focus();
    byId("upgrade-terms").scrollIntoView({ block: "nearest" });
  };
}
byId("not-now").onclick = () => {
  const from = document.querySelector(".buy[data-period=" + picked + "]");
  showTerms(null);
  from.focus();
};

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
  const period = picked; // what the terms said when the button was pressed
  try {
    await razorpay();
    const checkout = await call("POST", "/api/account/billing/checkout", { period });
    const page = new window.Razorpay({
      key: checkout.keyId,
      subscription_id: checkout.subscriptionId,
      name: "PromptBackup",
      description: "PromptBackup Pro, " + period,
      prefill: { email: byId("who").textContent },
      handler: (paid) => attempt(async () => {
        showTerms(null);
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
    showTerms(null);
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

const connect = connectSteps(
  { made: byId("made"), select: byId("connect-tool"), tested: byId("connect-tested"), box: byId("connect-guide"),
    said: byId("connect-said") },
  { tools: CONNECT_TOOLS, connectGuide, server: location.origin },
);
// the token is not to come back with the Back button either, which may restore the page as it was
addEventListener("pagehide", () => connect.forget());

byId("token-form").onsubmit = (event) => {
  event.preventDefault();
  attempt(async () => {
    const arrived = connect.awaitToken(); // a reply that comes after the page was left is not shown
    const { token } = await call("POST", "/api/account/tokens", { name: byId("token-name").value });
    arrived(token);
    byId("connect-tool").focus();
    await load();
    say("Token created.");
  });
};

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
