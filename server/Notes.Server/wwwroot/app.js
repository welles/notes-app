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
  /** Shift+Enter in a capture field: dotNetRef.CaptureAndOpenAsync(text) creates and opens it (the field is emptied first). */
  attachCaptureOpen(inputId, dotNetRef) {
    const input = document.getElementById(inputId);
    if (!input) return;
    input.addEventListener("keydown", (e) => {
      if (e.key !== "Enter" || !e.shiftKey) return;
      e.preventDefault();
      const text = input.value;
      window.notes.clearInput(input);
      if (text.trim()) dotNetRef.invokeMethodAsync("CaptureAndOpenAsync", text);
    });
  },
  /**
   * Underlays what dotNetRef.MarkInput(text) returns ([start, end, kind] in the text) in a one-line input: a layer
   * behind the transparent field with the same text, invisible except for the marks.
   */
  attachInputMarks(inputId, dotNetRef) {
    const input = document.getElementById(inputId);
    if (!input || input._notesMarks) return;
    const layer = document.createElement("div");
    layer.className = "notes-input-marks";
    layer.setAttribute("aria-hidden", "true");
    input.before(layer);
    input.classList.add("notes-input-marked");
    input._notesMarks = layer;
    const place = () => {
      const cs = getComputedStyle(input);
      for (const p of ["font", "letterSpacing", "wordSpacing", "paddingLeft", "paddingRight", "paddingTop", "paddingBottom", "textIndent"]) layer.style[p] = cs[p];
      Object.assign(layer.style, {
        left: input.offsetLeft + "px", top: input.offsetTop + "px", width: input.offsetWidth + "px", height: input.offsetHeight + "px",
        lineHeight: input.clientHeight - parseFloat(cs.paddingTop) - parseFloat(cs.paddingBottom) + "px",
      });
      layer.scrollLeft = input.scrollLeft;
    };
    const esc = (t) => t.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
    let seq = 0;
    const update = async () => {
      const text = input.value;
      const mine = ++seq;
      let marks = [];
      if (text.trim()) {
        try { marks = await dotNetRef.invokeMethodAsync("MarkInput", text); } catch { marks = []; }
      }
      if (mine !== seq) return; // typed on meanwhile
      let html = "", at = 0;
      for (const [start, end, kind] of marks) {
        html += esc(text.slice(at, start)) + `<mark class="notes-mark-${kind}">${esc(text.slice(start, end))}</mark>`;
        at = end;
      }
      layer.innerHTML = html + esc(text.slice(at));
      place();
    };
    input.addEventListener("input", update);
    for (const e of ["scroll", "keyup", "click", "select"]) input.addEventListener(e, () => { layer.scrollLeft = input.scrollLeft; });
    new ResizeObserver(place).observe(input);
    update();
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
  /**
   * options: label = accessible name of the dialog (default "Sticky", null keeps its own), focus = put the caret in (default true).
   * dotNetRef (optional): takes images – pasted or dropped ones are uploaded and inserted; "ImageFailed" is called on errors.
   */
  attachEditor(id, options, dotNetRef) {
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
    if (dotNetRef) {
      input._notesRef = dotNetRef;
      const take = (e, files) => {
        const images = [...(files || [])].filter((f) => f.type.startsWith("image/"));
        if (!images.length) return;
        e.preventDefault();
        window.notes.insertImages(input, images);
      };
      // Spreadsheet cells and documents bring a rendered image along with their text (in HTML or RTF): then the text.
      // A copied picture may carry its URL or file name as plain text, or HTML with nothing but the <img>: the picture.
      input.addEventListener("paste", (e) => {
        const cd = e.clipboardData;
        if (!cd) return;
        const html = cd.types.includes("text/html") ? cd.getData("text/html") : "";
        const htmlText = html.replace(/<img\b[^>]*>/gi, "").replace(/<[^>]*>/g, "").replace(/&nbsp;|\s/g, "");
        if (!cd.types.includes("text/rtf") && !htmlText) take(e, cd.files);
      });
      input.addEventListener("dragover", (e) => { if ([...e.dataTransfer.items].some((i) => i.type.startsWith("image/"))) e.preventDefault(); });
      input.addEventListener("drop", (e) => take(e, e.dataTransfer && e.dataTransfer.files));
    }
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
  /**
   * "[[" in an editor searches items to link: dotNetRef.SearchLinks(query) gives [{ title, markdown, short, url }], the
   * chosen one replaces "[[query" (arrow keys, Enter or Tab, Escape closes; a click works as well); one inserted as
   * [[short]] is told to dotNetRef.LinkChosen(short, url) first.
   */
  /** Chat field: Enter sends (Shift+Enter is a new line), the field grows with its text. */
  attachChatInput(id, dotNetRef) {
    const input = document.getElementById(id);
    if (!input) return;
    // Browsers with field-sizing grow the field themselves (also when the page empties it).
    const sized = CSS.supports('field-sizing', 'content');
    const grow = () => { if (sized) return; input.style.height = 'auto'; input.style.height = Math.min(input.scrollHeight, 200) + 'px'; };
    const onKey = e => {
      if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
        e.preventDefault();
        // The input events went ahead on the same connection: the page has the text.
        dotNetRef.invokeMethodAsync('Send').then(() => setTimeout(grow, 150), () => {});
      }
    };
    input.addEventListener('keydown', onKey);
    input.addEventListener('input', grow);
    input._notesChat = () => { input.removeEventListener('keydown', onKey); input.removeEventListener('input', grow); };
    input.focus();
  },

  detachChatInput(id) {
    const input = document.getElementById(id);
    if (input?._notesChat) { input._notesChat(); delete input._notesChat; }
  },

  scrollToEnd(id) {
    const list = document.getElementById(id);
    // Only when already near the end: someone reading further up is not pulled down.
    if (list && list.scrollHeight - list.scrollTop - list.clientHeight < 120) list.scrollTop = list.scrollHeight;
  },

  attachLinks(id, dotNetRef) {
    const input = document.getElementById(id);
    if (!input || input._notesLinks) return;
    input._notesLinks = true;
    const editor = input.closest(".notes-editor");
    const host = editor.parentElement;
    host.classList.add("notes-suggest-host");
    const box = document.createElement("div");
    box.className = "notes-suggest";
    box.setAttribute("role", "listbox");
    box.hidden = true;
    host.appendChild(box);
    let items = [], active = 0, start = -1, seq = 0, timer = 0;
    // Not inside a link already there ([[Titel]] as the editor shows it): that is no search.
    const typed = () => {
      const caret = input.selectionStart;
      if (input.selectionEnd !== caret || /^[^\[\]\n]*\]\]/.test(input.value.slice(caret))) return null;
      return /\[\[([^\[\]\n]{0,60})$/.exec(input.value.slice(0, caret));
    };
    // ++seq: a search still running does not open it again.
    const close = () => { clearTimeout(timer); ++seq; box.hidden = true; items = []; start = -1; };
    const render = () => {
      box.replaceChildren(...items.map((it, i) => {
        const row = document.createElement("div");
        row.className = "notes-suggest-item" + (i === active ? " active" : "");
        row.setAttribute("role", "option");
        row.setAttribute("aria-selected", String(i === active));
        row.textContent = it.title;
        row.addEventListener("mousedown", (e) => { e.preventDefault(); choose(i); });
        return row;
      }));
    };
    const place = () => {
      // Where the caret is: the highlighted copy up to it, with a marker at its end.
      const layer = input.previousElementSibling;
      const esc = (t) => t.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
      layer.innerHTML = esc(input.value.slice(0, input.selectionStart)) + '<span class="notes-caret">\u200b</span>';
      const caret = layer.querySelector(".notes-caret");
      const top = editor.offsetTop + caret.offsetTop + caret.offsetHeight - editor.scrollTop;
      const left = Math.min(editor.offsetLeft + caret.offsetLeft, Math.max(0, host.clientWidth - 280));
      layer.innerHTML = window.notes.highlight(input.value) + "\n";
      Object.assign(box.style, { top: top + 4 + "px", left: left + "px" });
    };
    const choose = (i) => {
      const it = items[i];
      const m = typed();
      if (!it || !m || input.readOnly) return close();
      start = m.index;
      input.focus({ preventScroll: true });
      input.setSelectionRange(start, input.selectionStart);
      // The page knows the link before the text arrives (same connection, in order).
      if (it.short && dotNetRef) dotNetRef.invokeMethodAsync("LinkChosen", it.short, it.url).catch(() => {});
      if (!document.execCommand("insertText", false, it.markdown)) {
        input.setRangeText(it.markdown, start, input.selectionEnd, "end");
        input.dispatchEvent(new Event("input", { bubbles: true }));
      }
      close();
    };
    const search = async () => {
      const m = typed();
      if (!m || input.readOnly) return close();
      const mine = ++seq;
      let found = [];
      try { found = await dotNetRef.invokeMethodAsync("SearchLinks", m[1]); } catch { found = []; }
      if (mine !== seq || !input.isConnected) return;
      if (!found.length) return close();
      items = found;
      active = 0;
      start = m.index;
      render();
      box.hidden = false;
      place();
    };
    // Searched once typing pauses, not on every keystroke.
    const check = () => {
      clearTimeout(timer);
      ++seq; // results for what was typed before do not count
      if (!typed() || input.readOnly) return close();
      timer = setTimeout(search, 120);
    };
    input.addEventListener("input", check);
    input.addEventListener("click", check);
    input.addEventListener("keyup", (e) => { if (["ArrowLeft", "ArrowRight", "Home", "End"].includes(e.key)) check(); });
    input.addEventListener("blur", () => setTimeout(close, 100));
    input.addEventListener("keydown", (e) => {
      if (e.isComposing) return;
      // Escape before the suggestions came: they do not come anymore.
      if (box.hidden) { if (e.key === "Escape") close(); return; }
      if (e.key === "ArrowDown" || e.key === "ArrowUp") {
        e.preventDefault();
        active = (active + (e.key === "ArrowDown" ? 1 : items.length - 1)) % items.length;
        render();
      } else if (e.key === "Enter" || e.key === "Tab") {
        e.preventDefault();
        choose(active);
      } else if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        close();
      }
    });
  },
  /** Opens the file chooser of an editor attached with images. */
  pickImages(id) {
    const input = document.getElementById(id);
    if (!input) return;
    const chooser = document.createElement("input");
    chooser.type = "file";
    chooser.accept = "image/*";
    chooser.multiple = true;
    chooser.addEventListener("change", () => window.notes.insertImages(input, [...chooser.files]));
    chooser.click();
  },
  /** Uploads images and puts their Markdown at the caret, each on a line of its own; then the editor saves as when typing. */
  async insertImages(input, files) {
    for (const file of files) {
      let ref;
      try {
        ref = await window.notes.uploadImage(file);
      } catch (err) {
        console.error("Image upload failed", err);
        if (input.isConnected) input._notesRef?.invokeMethodAsync("ImageFailed").catch(() => {});
        continue;
      }
      if (!input.isConnected) return; // closed meanwhile: the upload is harmless, the cleanup takes it
      const start = input.selectionStart, end = input.selectionEnd, value = input.value;
      const before = start > 0 && value[start - 1] !== "\n" ? "\n" : "";
      const after = end < value.length && value[end] !== "\n" ? "\n" : "";
      const text = `${before}![](${ref})${after}`;
      input.focus({ preventScroll: true });
      if (document.activeElement === input && document.execCommand("insertText", false, text)) continue; // undoable
      input.setRangeText(text, start, end, "end");
      input.dispatchEvent(new Event("input", { bubbles: true }));
    }
  },
  /**
   * Redraws a picture at most 2000 px wide or high (WebP, else JPEG where the browser cannot write WebP; orientation
   * applied, metadata such as GPS dropped), uploads it under its SHA-256 and returns its Markdown reference. GIFs stay
   * as they are (animation).
   */
  async uploadImage(file) {
    const types = { "image/webp": "webp", "image/jpeg": "jpg", "image/png": "png", "image/gif": "gif" };
    let blob = file;
    if (file.type !== "image/gif") {
      const bitmap = await createImageBitmap(file, { imageOrientation: "from-image" });
      const scale = Math.min(1, 2000 / Math.max(bitmap.width, bitmap.height));
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1, Math.round(bitmap.width * scale));
      canvas.height = Math.max(1, Math.round(bitmap.height * scale));
      const ctx = canvas.getContext("2d");
      ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
      bitmap.close();
      const encode = (type, quality) => new Promise((resolve) => canvas.toBlob(resolve, type, quality));
      blob = await encode("image/webp", 0.8);
      if (!blob || blob.type !== "image/webp") {
        // Safari writes PNG instead of WebP: JPEG, on white where the picture is transparent.
        ctx.globalCompositeOperation = "destination-over";
        ctx.fillStyle = "#fff";
        ctx.fillRect(0, 0, canvas.width, canvas.height);
        blob = await encode("image/jpeg", 0.85);
      }
    }
    const ext = blob && types[blob.type];
    if (!ext) throw new Error(`unsupported image type ${blob && blob.type}`);
    const bytes = await blob.arrayBuffer();
    const hash = [...new Uint8Array(await crypto.subtle.digest("SHA-256", bytes))].map((b) => b.toString(16).padStart(2, "0")).join("");
    const name = `${hash}.${ext}`;
    const response = await fetch(`/api/images/${name}`, { method: "PUT", body: bytes, headers: { "Content-Type": blob.type } });
    if (!response.ok) throw new Error(`upload failed: ${response.status}`);
    return `image:${name}`;
  },
  /** Focuses the editor's text field again (e.g. after a colour was picked). */
  focusEditor(id) {
    const input = document.getElementById(id);
    if (input) input.focus({ preventScroll: true });
  },
  /** The browser's location ({ latitude, longitude, accuracy } in metres), null if refused or not available. */
  currentPosition() {
    return new Promise((resolve) => {
      if (!navigator.geolocation) return resolve(null);
      navigator.geolocation.getCurrentPosition(
        (p) => resolve({ latitude: p.coords.latitude, longitude: p.coords.longitude, accuracy: p.coords.accuracy }),
        () => resolve(null),
        { enableHighAccuracy: true, timeout: 20000, maximumAge: 60000 });
    });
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
      .replace(/!\[[^\]]*\]\((?:image:[0-9a-f]{64}\.(?:webp|jpg|png|gif)|https:\/\/[^)\s]+)\)/g, '<span class="md-syn">$&</span>')
      .replace(/(!?)(\[)([^\]]+)(\]\()([^)]+)(\))/g, (m, bang, a, label, b, url, c) =>
        bang ? m : `<span class="md-syn">${a}</span><u>${label}</u><span class="md-syn">${b}${url}${c}</span>`)
      // A link as an editor shows it, without its id: [[Titel]].
      .replace(/(\[\[)([^\[\]\n]+)(\]\])/g, '<span class="md-syn">$1</span><u>$2</u><span class="md-syn">$3</span>');
    return text.split("\n").map((line) => {
      let m;
      if ((m = /^(#{1,3} )(.*)$/.exec(line))) return `<span class="md-syn">${esc(m[1])}</span><b>${inline(m[2])}</b>`;
      if ((m = /^(\s*[-*] \[[xX]\] )(.*)$/.exec(line))) return `<span class="md-mark">${esc(m[1])}</span><s class="md-done">${inline(m[2])}</s>`;
      if ((m = /^(\s*(?:[-*]|\d+\.)(?: \[ \])? )(.*)$/.exec(line))) return `<span class="md-mark">${esc(m[1])}</span>${inline(m[2])}`;
      if (/^\s*(---|\*\*\*)\s*$/.test(line)) return `<span class="md-syn">${esc(line)}</span>`;
      return inline(line);
    }).join("\n");
  },

  // ---- Swiping rows (touch) -------------------------------------------------------------------------------------
  /**
   * Rows with data-swipe-id inside the container can be swiped sideways with a finger, like mails in Gmail: far enough
   * calls dotNetRef.SwipeAsync(id, "right" | "left"). The row follows the finger and shows .swipe-right / .swipe-left
   * (with .swipe-armed once letting go would count). Mouse and pen are left alone.
   */
  attachSwipe(containerId, dotNetRef) {
    const container = document.getElementById(containerId);
    if (!container || container._notesSwipe) return;
    container._notesSwipe = true;
    let row = null, startX = 0, startY = 0, dx = 0, swiping = false, id = null;
    const threshold = () => Math.min(96, row.offsetWidth * 0.3);
    const reset = () => {
      if (!row) return;
      row.style.transform = "";
      row.classList.remove("swiping", "swipe-right", "swipe-left", "swipe-armed");
      row = null;
    };
    container.addEventListener("pointerdown", (e) => {
      if (e.pointerType !== "touch") return;
      const target = e.target instanceof Element ? e.target.closest("[data-swipe-id]") : null;
      if (!target || !container.contains(target)) return;
      row = target; id = target.dataset.swipeId; startX = e.clientX; startY = e.clientY; dx = 0; swiping = false;
    });
    container.addEventListener("pointermove", (e) => {
      if (!row || e.pointerType !== "touch") return;
      const x = e.clientX - startX, y = e.clientY - startY;
      if (!swiping) {
        if (Math.abs(y) > 12 && Math.abs(y) > Math.abs(x)) { reset(); return; } // scrolling
        if (Math.abs(x) < 12) return;
        swiping = true;
        row.classList.add("swiping");
      }
      dx = x;
      row.style.transform = `translateX(${dx}px)`;
      row.classList.toggle("swipe-right", dx > 0);
      row.classList.toggle("swipe-left", dx < 0);
      row.classList.toggle("swipe-armed", Math.abs(dx) >= threshold());
    });
    const end = () => {
      if (!row) return;
      const done = swiping && Math.abs(dx) >= threshold();
      const direction = dx > 0 ? "right" : "left";
      const swipedId = id;
      if (swiping) {
        // The click that follows the finger lifting must not also tick or open the row.
        const swallow = (ev) => { ev.stopPropagation(); ev.preventDefault(); };
        const swiped = row;
        swiped.addEventListener("click", swallow, { capture: true, once: true });
        setTimeout(() => swiped.removeEventListener("click", swallow, { capture: true }), 400);
      }
      reset();
      if (done) dotNetRef.invokeMethodAsync("SwipeAsync", swipedId, direction);
    };
    container.addEventListener("pointerup", end);
    container.addEventListener("pointercancel", reset);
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
      if (e.target instanceof Element && e.target.closest(".md a, .md-card")) e.stopPropagation();
    }, true);
  },
};
