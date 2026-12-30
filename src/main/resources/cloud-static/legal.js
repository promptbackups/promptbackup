// Draws the page's text (Markdown) with the app's own renderer, which never turns text into markup of its own.
const text = document.getElementById("text");
fetch(location.pathname + ".md").then(async (response) => {
  if (!response.ok) throw new Error(response.status);
  text.innerHTML = window.PromptBackupMarkdown.renderMarkdown(await response.text());
  document.title = (text.querySelector("h1")?.textContent || "") + " · PromptBackup Cloud";
}).catch(() => { text.textContent = "This page could not be loaded. Reload to try again."; });
