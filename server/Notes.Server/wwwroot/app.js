window.notes = {
  async copyFromUrl(url) {
    try {
      const response = await fetch(url, { cache: "no-store" });
      if (!response.ok) return false;
      await navigator.clipboard.writeText(await response.text());
      return true;
    } catch { return false; }
  },

  setCookie(name, value) {
    document.cookie = `${name}=${encodeURIComponent(value)}; path=/; max-age=31536000; SameSite=Lax`;
  },
  /** View settings of this browser that the server never needs (e.g. the sort order of a list). */
  getLocal(key) {
    try { return localStorage.getItem(key); } catch { return null; }
  },
  setLocal(key, value) {
    try { localStorage.setItem(key, value); } catch { /* private mode: not remembered */ }
  },

  // ---- Quick capture -------------------------------------------------------------------------------------------
  attachCapture(inputId, dotNetRef, label) {
    const input = document.getElementById(inputId);
    if (!input) return;
    input._notesRef = dotNetRef;
    input.setAttribute("aria-label", label || "Schnell notieren");
    input.addEventListener("keydown", (e) => {
      if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); window.notes.submitCapture(inputId); }
      else if (e.key === "Escape") { window.notes.clearInput(input); input.blur(); }
    });
  },
  submitCapture(inputId) {
    const input = document.getElementById(inputId);
    if (!input || !input._notesRef) return;
    const text = input.value;
    window.notes.clearInput(input);
    if (text.trim()) input._notesRef.invokeMethodAsync("CaptureAsync", text);
  },
  /** Empties a field the way typing would, so a bound value follows in order with the keystrokes after it. */
  clearInput(input) {
    input.value = "";
    input.dispatchEvent(new Event("input", { bubbles: true }));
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
  /** options: label = accessible name of the dialog (default "Sticky", null keeps its own), focus = put the caret in (default true). */
  attachEditor(id, options) {
    const input = document.getElementById(id);
    if (!input) return;
    const { label = "Sticky", focus: wantsFocus = true } = options || {};
    const layer = input.previousElementSibling;
    if (label) input.closest("[role=dialog]")?.setAttribute("aria-label", label); // the sticky dialog has no visible title
    // Textarea and layer always have the full text height; the wrapper (.notes-editor) scrolls both together.
    const update = () => {
      layer.innerHTML = window.notes.highlight(input.value) + "\n";
      input.style.height = "auto";
      input.style.height = input.scrollHeight + "px";
      layer.style.height = input.style.height;
    };
    input.addEventListener("input", update);
    update();
    const focus = () => {
      input.focus({ preventScroll: true });
      input.setSelectionRange(input.value.length, input.value.length);
      input.parentElement.scrollTop = input.parentElement.scrollHeight; // caret at the end is in view
    };
    if (!wantsFocus) return;
    focus();
    // MudDialog may move focus to its own focus trap right after opening.
    setTimeout(() => { if (document.activeElement !== input && input.isConnected) focus(); }, 150);
  },
  /** Focuses the editor's text field again (e.g. after a colour was picked). */
  focusEditor(id) {
    const input = document.getElementById(id);
    if (input) input.focus({ preventScroll: true });
  },
  /** Moves focus into a colour row (by container id, or the open popover): the selected swatch, else the first. */
  focusSwatch(containerId) {
    setTimeout(() => {
      const root = containerId ? document.getElementById(containerId) : document.querySelector(".mud-popover-open");
      const swatch = root && (root.querySelector(".notes-swatch[aria-checked='true']") || root.querySelector(".notes-swatch"));
      if (swatch) swatch.focus();
    }, 60);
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
    // The topmost open dialog, if any (MudBlazor renders each in its own container, newest last).
    const topDialog = () => {
      const all = document.querySelectorAll(".mud-dialog-container");
      return all.length ? all[all.length - 1] : null;
    };
    document.addEventListener("keydown", (e) => {
      const t = e.target;
      const typing = t && (t.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(t.tagName));
      const dialog = topDialog();
      // "N" focuses quick capture on wide screens, or opens "Neu" on narrow ones (not while a dialog is open).
      if ((e.key === "n" || e.key === "N") && !typing && !dialog && !e.ctrlKey && !e.metaKey && !e.altKey) {
        const input = document.getElementById("notes-capture-input") || document.querySelector(".notes-page-capture input");
        if (input && input.offsetParent) { e.preventDefault(); input.focus(); return; }
        const fab = document.querySelector(".notes-fab");
        if (fab) { e.preventDefault(); fab.click(); }
        return;
      }
      // Ctrl+Enter in the editor closes it (it saves on closing) – only when the editor is the topmost dialog.
      if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
        const done = dialog && dialog.querySelector(".notes-sticky-dialog [aria-label='Fertig']");
        if (done) { e.preventDefault(); done.click(); }
        return;
      }
      // Inline name fields: Enter confirms, Escape restores.
      if (t && t.classList && t.classList.contains("notes-inline-input")) {
        if (e.key === "Enter") { e.preventDefault(); t.blur(); }
        else if (e.key === "Escape") { e.preventDefault(); t.value = t.dataset.original ?? t.value; t.blur(); }
      }
    });
    // Inline name fields carry their stored name in data-original: Escape and an emptied field go back to it.
    document.addEventListener("focusout", (e) => {
      const t = e.target;
      if (t && t.classList && t.classList.contains("notes-inline-input") && !t.value.trim() && t.dataset.original) t.value = t.dataset.original;
    });
    // Links in rendered Markdown open (new tab) without also opening the sticky they are on.
    window.addEventListener("click", (e) => {
      if (e.target instanceof Element && e.target.closest(".md a")) e.stopPropagation();
    }, true);
  },
};
