window.notes = {
  setCookie(name, value) {
    document.cookie = `${name}=${encodeURIComponent(value)}; path=/; max-age=31536000; SameSite=Lax`;
  },

  // ---- Quick capture -------------------------------------------------------------------------------------------
  attachCapture(inputId, dotNetRef) {
    const input = document.getElementById(inputId);
    if (!input) return;
    input._notesRef = dotNetRef;
    input.setAttribute("aria-label", "Schnell notieren");
    input.addEventListener("keydown", (e) => {
      if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); window.notes.submitCapture(inputId); }
      else if (e.key === "Escape") { input.value = ""; input.blur(); }
    });
  },
  submitCapture(inputId) {
    const input = document.getElementById(inputId);
    if (!input || !input._notesRef) return;
    const text = input.value;
    input.value = "";
    if (text.trim()) input._notesRef.invokeMethodAsync("CaptureAsync", text);
  },
  /** Reads and clears the quick capture field (for "open in editor"). */
  takeCapture(inputId) {
    const input = document.getElementById(inputId);
    if (!input) return "";
    const text = input.value;
    input.value = "";
    return text;
  },

  // ---- Editor: textarea over a highlighted copy of its text ---------------------------------------------------
  attachEditor(id) {
    const input = document.getElementById(id);
    if (!input) return;
    const layer = input.previousElementSibling;
    const update = () => {
      layer.innerHTML = window.notes.highlight(input.value) + "\n";
      input.style.height = "auto";
      input.style.height = input.scrollHeight + "px";
      layer.style.height = input.style.height;
    };
    input.addEventListener("input", update);
    update();
    input.focus();
    input.setSelectionRange(input.value.length, input.value.length);
  },
  /**
   * Markdown highlighting that keeps every character where it is (the caret belongs to the textarea on top):
   * no size or font changes, only colour, faux bold (text-shadow), underline and strike-through.
   */
  highlight(text) {
    const esc = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
    const inline = (s) => esc(s)
      .replace(/(`)([^`]+)(`)/g, '<span class="md-syn">$1</span><code>$2</code><span class="md-syn">$3</span>')
      .replace(/(\*\*)([^*]+)(\*\*)/g, '<span class="md-syn">$1</span><b>$2</b><span class="md-syn">$3</span>')
      .replace(/(~~)([^~]+)(~~)/g, '<span class="md-syn">$1</span><s>$2</s><span class="md-syn">$3</span>')
      .replace(/(\[)([^\]]+)(\]\()([^)]+)(\))/g, '<span class="md-syn">$1</span><u>$2</u><span class="md-syn">$3$4$5</span>');
    return text.split("\n").map((line) => {
      let m;
      if ((m = /^(#{1,3} )(.*)$/.exec(line))) return `<span class="md-syn">${esc(m[1])}</span><b>${inline(m[2])}</b>`;
      if ((m = /^(\s*[-*] \[[xX]\] )(.*)$/.exec(line))) return `<span class="md-mark">${esc(m[1])}</span><s class="md-done">${inline(m[2])}</s>`;
      if ((m = /^(\s*(?:[-*]|\d+\.)(?: \[ \])? )(.*)$/.exec(line))) return `<span class="md-mark">${esc(m[1])}</span>${inline(m[2])}`;
      if (/^\s*(---|\*\*\*)\s*$/.test(line)) return `<span class="md-syn">${esc(line)}</span>`;
      return inline(line);
    }).join("\n");
  },

  init() {
    if (window.notes._initialized) return;
    window.notes._initialized = true;
    document.addEventListener("keydown", (e) => {
      const t = e.target;
      const typing = t && (t.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(t.tagName));
      // "N" focuses quick capture on wide screens, or opens "Neu" on narrow ones.
      if ((e.key === "n" || e.key === "N") && !typing && !e.ctrlKey && !e.metaKey && !e.altKey) {
        const input = document.getElementById("notes-capture-input");
        if (input && input.offsetParent) { e.preventDefault(); input.focus(); return; }
        const fab = document.querySelector(".notes-fab");
        if (fab) { e.preventDefault(); fab.click(); }
        return;
      }
      // Ctrl+Enter in the editor closes it (it saves on closing).
      if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
        const done = document.querySelector(".notes-sticky-dialog [aria-label='Fertig']");
        if (done) { e.preventDefault(); done.click(); }
        return;
      }
      // Inline name fields: Enter confirms, Escape restores.
      if (t && t.classList && t.classList.contains("notes-inline-input")) {
        if (e.key === "Enter") { e.preventDefault(); t.blur(); }
        else if (e.key === "Escape") { t.value = t.defaultValue; t.blur(); }
      }
    });
    // Links in rendered Markdown open (new tab) without also opening the post-it they are on.
    window.addEventListener("click", (e) => {
      if (e.target instanceof Element && e.target.closest(".md a")) e.stopPropagation();
    }, true);
  },
};
