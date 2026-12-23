import {
  GoogleAuthProvider, createUserWithEmailAndPassword, sendEmailVerification, sendPasswordResetEmail,
  signInWithEmailAndPassword, signInWithPopup,
} from "https://www.gstatic.com/firebasejs/12.6.0/firebase-auth.js";
import { auth, call, say, showLegalLinks } from "/firebase.js";

showLegalLinks();

const email = document.getElementById("email");
const password = document.getElementById("password");

async function enter(user) {
  await call("POST", "/api/session", { idToken: await user.getIdToken(true) });
  // signing in on the way to connecting a computer: back to that
  location.assign(sessionStorage.getItem("connect") ? "/connect.html" : "/profile.html");
}

async function attempt(action) {
  say("Working…");
  try {
    await action();
  } catch (error) {
    say(error.code ? "Sign-in failed (" + error.code.replace("auth/", "") + ")." : error.message, true);
  }
}

document.getElementById("google").onclick = () =>
  attempt(async () => enter((await signInWithPopup(auth, new GoogleAuthProvider())).user));

document.getElementById("email-form").onsubmit = (event) => {
  event.preventDefault();
  attempt(async () => enter((await signInWithEmailAndPassword(auth, email.value, password.value)).user));
};

document.getElementById("create").onclick = () => attempt(async () => {
  if (!email.reportValidity() || !password.reportValidity()) return say("");
  const made = await createUserWithEmailAndPassword(auth, email.value, password.value);
  await sendEmailVerification(made.user);
  say("Check your email, open the link, then choose Sign in.");
});

document.getElementById("reset").onclick = () => attempt(async () => {
  if (!email.reportValidity()) return say("");
  await sendPasswordResetEmail(auth, email.value);
  say("If that address has an account, a reset link is on its way.");
});
