// One payment's receipt, in PromptBackup's name. The payment's number is after the # of the address; what it says is
// read again for whoever is signed in, so nobody sees another person's.

const day = (when) => new Date(when).toLocaleDateString(undefined, { dateStyle: "long" });
const rupees = (paise) => "Rs " + (paise / 100).toLocaleString("en-IN", { minimumFractionDigits: paise % 100 ? 2 : 0 });

/** What the receipt lists, as [name, value]; what Razorpay didn't tell is left out. */
export function receiptLines(payment, email) {
  return [
    ["Paid", payment.paidAt && day(payment.paidAt)],
    ["For", "PromptBackup Cloud Pro, " + payment.period],
    ["Time paid for", payment.from && payment.to && day(payment.from) + " to " + day(payment.to)],
    ["Amount paid", rupees(payment.amountPaise)],
    ["Account", email],
    ["Payment number", payment.id],
    ["Payment taken by", "Razorpay"],
  ].filter(([, value]) => value);
}

async function read(path) {
  const response = await fetch(path);
  if (response.status === 401) {
    location.assign("/signin.html");
    return new Promise(() => {}); // the page is leaving
  }
  if (!response.ok) throw new Error("HTTP " + response.status);
  return response.json();
}

async function show() {
  const byId = (id) => document.getElementById(id);
  const say = (text) => { byId("message").textContent = text; };
  const id = new URLSearchParams("id=" + location.hash.slice(1)).get("id");
  byId("receipt").hidden = byId("print").hidden = true;
  say("Getting your receipt…");
  try {
    const [me, payments] = await Promise.all([read("/api/account"), read("/api/account/billing/payments")]);
    const payment = id && payments.find((p) => p.id === id);
    if (!payment) {
      say("This account has no such payment. Open the receipt from Payments on your account page.");
      return;
    }
    byId("lines").replaceChildren(...receiptLines(payment, me.email).map(([name, value]) => {
      const line = document.createElement("div");
      line.append(Object.assign(document.createElement("dt"), { textContent: name }),
        Object.assign(document.createElement("dd"), { textContent: value }));
      return line;
    }));
    byId("test").hidden = !payment.test;
    if (payment.paidAt) document.title = "PromptBackup receipt, " + day(payment.paidAt); // the PDF's file name
    byId("receipt").hidden = byId("print").hidden = false;
    say("");
  } catch {
    say("Your receipt can't be shown just now. Try again in a minute.");
  }
}

if (typeof document !== "undefined") {
  document.getElementById("print").onclick = () => window.print();
  window.addEventListener("hashchange", show);
  show();
}
