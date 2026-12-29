const CATEGORIES = [
  "AI Instructions",
  "Writing",
  "Coding",
  "Research",
  "Learning",
  "Business",
  "Image Generation",
  "Other"
];
const LEGACY_STORAGE_KEY = "promptvault.prompts.v1";
const COMMUNITY_PAGE_SIZE = 30;
const $ = (id) => document.getElementById(id);

const hasNative = Boolean(window.AndroidBridge && typeof AndroidBridge.getPersonalPrompts === "function");

let prompts = [];
let activeFilter = "all";
let communityType = "ALL";
let communityForDevs = false;
let communityDatasetTotal = 0;
let communityReady = false;
let lastCommunityItems = [];
let selectedCommunity = new Set();
let previewCommunityItem = null;
let toastTimer;
let searchDebounce;

function escapeHTML(value = "") {
  return String(value).replace(/[&<>"']/g, (c) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;"
  }[c]));
}

function showToast(message) {
  const toast = $("toast");
  toast.textContent = message;
  toast.classList.add("show");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.remove("show"), 2400);
}

function niceDate(value) {
  if (!value) return "Just now";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "Just now";
  return date.toLocaleDateString(undefined, { month: "short", day: "numeric" });
}

function setSidebarOpen(open) {
  $("sidebar").classList.toggle("open", open);
  $("sidebarScrim").hidden = !open;
}

function migrateLegacyLocalStorage() {
  if (!hasNative || typeof AndroidBridge.migrateLegacyPrompts !== "function") return;
  try {
    const raw = localStorage.getItem(LEGACY_STORAGE_KEY);
    if (!raw || raw === "[]") return;
    const res = JSON.parse(AndroidBridge.migrateLegacyPrompts(raw));
    if (res && res.ok) {
      localStorage.removeItem(LEGACY_STORAGE_KEY);
      if (res.added > 0) showToast(`Migrated ${res.added} saved prompt(s) to offline vault.`);
    }
  } catch (err) {
    console.warn("Legacy migration skipped", err);
  }
}

function reloadPersonalPrompts() {
  if (hasNative) {
    try {
      const parsed = JSON.parse(AndroidBridge.getPersonalPrompts() || "[]");
      prompts = Array.isArray(parsed) ? parsed : [];
    } catch {
      prompts = [];
    }
    return;
  }
  try {
    const saved = JSON.parse(localStorage.getItem(LEGACY_STORAGE_KEY) || "[]");
    prompts = Array.isArray(saved) ? saved : [];
  } catch {
    prompts = [];
  }
}

function copyText(text) {
  if (window.AndroidBridge && typeof AndroidBridge.copyText === "function") {
    AndroidBridge.copyText(text);
    return;
  }
  navigator.clipboard?.writeText(text)
    .then(() => showToast("Copied to clipboard!"))
    .catch(() => showToast("Copy failed."));
}

function renderCategories() {
  $("categoryList").innerHTML = CATEGORIES.map((cat) => {
    const count = prompts.filter((p) => p.category === cat).length;
    return (
      `<button class="nav-item ${activeFilter === cat ? "active" : ""}" type="button" data-filter="${escapeHTML(cat)}">` +
      `<span>◇</span>${escapeHTML(cat)}<span class="nav-count">${count}</span></button>`
    );
  }).join("");
}

function updateStatsAndNav() {
  const favorites = prompts.filter((p) => p.favorite).length;
  $("allCount").textContent = prompts.length;
  $("favNavCount").textContent = favorites;
  $("statTotal").textContent = prompts.length;
  $("statFavorites").textContent = favorites;
  $("statCommunity").textContent = communityReady ? communityDatasetTotal.toLocaleString() : "…";
  $("communityCount").textContent = communityReady ? communityDatasetTotal.toLocaleString() : "…";
  document.querySelectorAll(".nav-item[data-filter]").forEach((n) => {
    n.classList.toggle("active", n.dataset.filter === activeFilter);
  });
}

function render() {
  renderCategories();
  if (activeFilter === "community") {
    renderCommunity();
    return;
  }

  $("communityFilters").hidden = true;
  $("communityActions").hidden = true;
  $("searchInput").placeholder = "Search prompts, content or tags…";
  $("pageEyebrow").textContent = "YOUR PERSONAL PROMPT VAULT";
  $("pageSubtitle").textContent = "Create, organize, and copy prompts — including from your Quick Settings tile.";

  const names = { all: "All prompts", favorites: "Favorites" };
  const title = names[activeFilter] || activeFilter;
  $("pageTitle").textContent = title;
  $("currentView").textContent = title;
  $("listHeading").textContent = activeFilter === "favorites" ? "Your favorites" : activeFilter === "all" ? "Your prompts" : activeFilter;

  const query = $("searchInput").value.trim().toLowerCase();
  const shown = prompts.filter((p) => {
    const matchesFilter = activeFilter === "all"
      || (activeFilter === "favorites" ? p.favorite : p.category === activeFilter);
    if (!matchesFilter) return false;
    if (!query) return true;
    const haystack = [p.title, p.content, p.category, ...(p.tags || [])].join(" ").toLowerCase();
    return query.split(/\s+/).every((tok) => haystack.includes(tok));
  });

  const sort = $("sortSelect").value;
  shown.sort((a, b) => {
    if (sort === "az") return a.title.localeCompare(b.title);
    if (sort === "created") return new Date(b.createdAt) - new Date(a.createdAt);
    return new Date(b.updatedAt) - new Date(a.updatedAt);
  });

  updateStatsAndNav();
  $("resultCount").textContent = `${shown.length} ${shown.length === 1 ? "item" : "items"}`;

  if (!shown.length) {
    const hasAny = prompts.length > 0;
    $("promptGrid").innerHTML =
      `<div class="empty-state"><div class="empty-icon">✧</div>` +
      `<h3>${query ? "No matching prompts" : hasAny ? "Nothing here yet" : "Your prompt vault starts here"}</h3>` +
      `<p>${query ? "Try another search term." : hasAny ? "Save a prompt in this view or pick one from the Community pack." : "Create your first prompt or save prompts from the offline Community pack."}</p>` +
      `${!query ? '<button class="primary-button" id="emptyAddBtn" type="button">＋ New prompt</button>' : ""}` +
      `${!query && !hasAny ? ' <button class="secondary-button" id="emptyCommunityBtn" type="button">Browse Community pack</button>' : ""}` +
      `</div>`;
    $("emptyAddBtn")?.addEventListener("click", () => openModal());
    $("emptyCommunityBtn")?.addEventListener("click", () => {
      activeFilter = "community";
      render();
    });
    return;
  }

  $("promptGrid").innerHTML = shown.map((p) => (
    `<article class="prompt-card">` +
    `<div class="card-top"><span class="category-pill">${escapeHTML(p.category)}</span>` +
    `<div class="card-actions">` +
    `<button class="mini-action ${p.favorite ? "favorite" : ""}" type="button" data-action="favorite" data-id="${escapeHTML(p.id)}" aria-label="Toggle favorite">${p.favorite ? "★" : "☆"}</button>` +
    `<button class="mini-action" type="button" data-action="edit" data-id="${escapeHTML(p.id)}" aria-label="Edit prompt">✎</button>` +
    `<button class="mini-action" type="button" data-action="delete" data-id="${escapeHTML(p.id)}" aria-label="Delete prompt">⌫</button>` +
    `</div></div>` +
    `<h3>${escapeHTML(p.title)}</h3>` +
    `<p class="prompt-preview">${escapeHTML(p.content)}</p>` +
    `<div class="tag-row">${(p.tags || []).slice(0, 4).map((t) => `<span class="tag">#${escapeHTML(t)}</span>`).join("")}</div>` +
    `<div class="card-bottom"><span class="updated-label">Updated ${niceDate(p.updatedAt)}</span>` +
    `<button class="copy-button" type="button" data-action="copy" data-id="${escapeHTML(p.id)}">▣ Copy</button></div>` +
    `</article>`
  )).join("");
}

function updateCommunitySelectionButton() {
  $("importSelectedBtn").textContent = `Save selected (${selectedCommunity.size})`;
  $("importSelectedBtn").disabled = selectedCommunity.size === 0;
}

function communityCardHTML(p) {
  const checked = selectedCommunity.has(p.id) ? " checked" : "";
  return (
    `<article class="prompt-card community-card">` +
    `<input class="community-select" type="checkbox" data-community-select="${p.id}" aria-label="Select ${escapeHTML(p.title)}"${checked}>` +
    `<div class="card-top"><span class="category-pill">${escapeHTML(p.type)}${p.forDevs ? " · DEVS" : ""}</span>` +
    `${p.saved ? '<span class="saved-pill">Saved ✓</span>' : ""}</div>` +
    `<h3>${escapeHTML(p.title)}</h3>` +
    `<p class="prompt-preview">${escapeHTML(p.preview)}</p>` +
    `<div class="community-meta">${p.contributor ? `By ${escapeHTML(p.contributor)}` : "Community contributor"}</div>` +
    `<div class="community-bottom">` +
    `<button class="secondary-button" type="button" data-community-action="preview" data-id="${p.id}">Preview</button>` +
    `<button class="copy-button" type="button" data-community-action="copy" data-id="${p.id}">▣ Copy</button>` +
    `<button class="copy-button" type="button" data-community-action="save" data-id="${p.id}"${p.saved ? " disabled" : ""}>${p.saved ? "Saved" : "＋ Save"}</button>` +
    `</div></article>`
  );
}

function renderCommunity(append = false) {
  $("communityFilters").hidden = false;
  $("communityActions").hidden = false;
  $("searchInput").placeholder = "Search community prompts…";
  $("pageEyebrow").textContent = "OFFLINE BUNDLED COLLECTION · PROMPTS.CHAT";
  $("pageTitle").textContent = "Community pack";
  $("pageSubtitle").textContent = "Search, copy, or save prompts to your Vault. Everything works 100% offline.";
  $("currentView").textContent = "Community pack";
  $("listHeading").textContent = "prompts.chat collection";

  if (!hasNative) {
    updateStatsAndNav();
    $("communityActions").hidden = true;
    $("resultCount").textContent = "Android only";
    $("promptGrid").innerHTML = `<div class="empty-state"><div class="empty-icon">◈</div><h3>Open in PromptVault Android app</h3><p>The bundled offline community pack is served directly from the app SQLite database.</p></div>`;
    return;
  }

  const query = $("searchInput").value.trim();
  const sort = $("sortSelect").value;
  const fetchOffset = append ? lastCommunityItems.length : 0;
  let data = { ready: false, seeding: false, total: 0, datasetTotal: 0, items: [] };
  try {
    data = JSON.parse(AndroidBridge.queryCommunity(
      query, communityType, communityForDevs, sort, COMMUNITY_PAGE_SIZE, fetchOffset
    ));
  } catch (err) {
    console.warn("Community query failed", err);
  }

  communityReady = Boolean(data.ready);
  communityDatasetTotal = Number(data.datasetTotal || 0);
  updateStatsAndNav();

  if (!communityReady) {
    $("communityActions").hidden = true;
    $("resultCount").textContent = "Preparing…";
    $("promptGrid").innerHTML =
      `<div class="empty-state"><div class="empty-icon">◈</div>` +
      `<h3>Indexing offline community pack…</h3>` +
      `<p>Preparing 3,259 prompts for instant search. This only runs once on first launch.</p></div>`;
    return;
  }

  const pageItems = Array.isArray(data.items) ? data.items : [];
  lastCommunityItems = append ? lastCommunityItems.concat(pageItems) : pageItems;
  const total = Number(data.total || 0);
  $("resultCount").textContent = `${total.toLocaleString()} ${total === 1 ? "prompt" : "prompts"}`;
  updateCommunitySelectionButton();

  if (!lastCommunityItems.length) {
    $("promptGrid").innerHTML =
      `<div class="empty-state"><div class="empty-icon">⌕</div>` +
      `<h3>No matching community prompts</h3><p>Try a different keyword or filter chip.</p></div>`;
    return;
  }

  $("promptGrid").innerHTML = lastCommunityItems.map(communityCardHTML).join("") +
    (total > lastCommunityItems.length
      ? `<div class="load-more-wrap"><button class="secondary-button" id="loadMoreBtn" type="button">Load more (${(total - lastCommunityItems.length).toLocaleString()} remaining)</button></div>`
      : "");

  $("loadMoreBtn")?.addEventListener("click", () => renderCommunity(true));
}

function getFullCommunityPrompt(id) {
  if (!hasNative) return null;
  try {
    const item = JSON.parse(AndroidBridge.getCommunityPrompt(id) || "{}");
    return item && item.content ? item : null;
  } catch {
    return null;
  }
}

function saveCommunityIds(ids) {
  if (!hasNative || !ids.length) return;
  try {
    const res = JSON.parse(AndroidBridge.importCommunityIds(JSON.stringify(ids)));
    reloadPersonalPrompts();
    selectedCommunity.clear();
    render();
    if (res.ok) {
      showToast(`${res.added} saved${res.skipped ? `, ${res.skipped} already in Vault` : ""}.`);
    } else {
      showToast("Could not save selected prompts.");
    }
  } catch {
    showToast("Could not save selected prompts.");
  }
}

function openPreviewModal(id) {
  const item = getFullCommunityPrompt(id);
  if (!item) return;
  previewCommunityItem = item;
  const listItem = lastCommunityItems.find((x) => x.id === id);
  const alreadySaved = Boolean(listItem && listItem.saved);
  $("previewMeta").textContent = `${item.type}${item.forDevs ? " · FOR DEVS" : ""}${item.contributor ? " · BY " + item.contributor.toUpperCase() : ""}`;
  $("previewTitle").textContent = item.title;
  $("previewContent").textContent = item.content;
  $("previewSaveBtn").disabled = alreadySaved;
  $("previewSaveBtn").textContent = alreadySaved ? "Saved in Vault ✓" : "＋ Save to Vault";
  $("previewBackdrop").hidden = false;
}

function closePreviewModal() {
  $("previewBackdrop").hidden = true;
  previewCommunityItem = null;
}

function openModal(prompt = null) {
  $("promptForm").reset();
  $("promptId").value = prompt?.id || "";
  $("promptTitle").value = prompt?.title || "";
  $("promptCategory").value = prompt?.category || "AI Instructions";
  $("promptTags").value = (prompt?.tags || []).join(", ");
  $("promptContent").value = prompt?.content || "";
  $("modalTitle").textContent = prompt ? "Edit prompt" : "Create a prompt";
  $("modalBackdrop").hidden = false;
  setTimeout(() => $("promptTitle").focus(), 50);
}

function closeModal() {
  $("modalBackdrop").hidden = true;
}

function handleForm(event) {
  event.preventDefault();
  const id = $("promptId").value.trim();
  const payload = {
    id,
    title: $("promptTitle").value.trim(),
    category: $("promptCategory").value,
    content: $("promptContent").value.trim(),
    tags: $("promptTags").value.split(",").map((t) => t.trim()).filter(Boolean).slice(0, 10)
  };
  if (!payload.title || !payload.content) {
    showToast("Add a name and prompt text first.");
    return;
  }

  if (hasNative) {
    const res = JSON.parse(AndroidBridge.savePrompt(JSON.stringify(payload)));
    if (!res.ok) {
      showToast(res.error || "Could not save prompt.");
      return;
    }
    reloadPersonalPrompts();
  } else {
    const now = new Date().toISOString();
    if (id) {
      const existing = prompts.find((p) => p.id === id);
      if (existing) Object.assign(existing, payload, { updatedAt: now });
    } else {
      prompts.unshift({ ...payload, id: String(Date.now()), favorite: false, createdAt: now, updatedAt: now });
    }
    localStorage.setItem(LEGACY_STORAGE_KEY, JSON.stringify(prompts));
  }

  closeModal();
  render();
  showToast(id ? "Prompt updated." : "Prompt saved.");
}

function handleCardAction(event) {
  const btn = event.target.closest("[data-action]");
  if (!btn) return;
  const { action, id } = btn.dataset;
  const p = prompts.find((item) => item.id === id);
  if (!p) return;

  if (action === "copy") {
    copyText(p.content);
  } else if (action === "edit") {
    openModal(p);
  } else if (action === "favorite") {
    if (hasNative) {
      const isFav = AndroidBridge.toggleFavorite(id);
      reloadPersonalPrompts();
      render();
      showToast(isFav ? "Added to favorites." : "Removed from favorites.");
    } else {
      p.favorite = !p.favorite;
      p.updatedAt = new Date().toISOString();
      render();
    }
  } else if (action === "delete" && confirm(`Delete "${p.title}"? This cannot be undone.`)) {
    if (hasNative) {
      AndroidBridge.deletePrompt(id);
      reloadPersonalPrompts();
    } else {
      prompts = prompts.filter((item) => item.id !== id);
    }
    render();
    showToast("Prompt deleted.");
  }
}

function exportBackup() {
  if (hasNative && typeof AndroidBridge.exportBackup === "function") {
    AndroidBridge.exportBackup();
    return;
  }
  const backup = JSON.stringify({ app: "PromptVault", version: 2, exportedAt: new Date().toISOString(), prompts }, null, 2);
  const blob = new Blob([backup], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = "promptvault-backup.json";
  a.click();
  URL.revokeObjectURL(url);
  showToast("Backup exported.");
}

function importBackup(file) {
  const reader = new FileReader();
  reader.onload = () => {
    try {
      const raw = String(reader.result || "");
      if (hasNative && typeof AndroidBridge.importBackup === "function") {
        const res = JSON.parse(AndroidBridge.importBackup(raw));
        if (!res.ok) {
          showToast(res.error || "That file is not a valid PromptVault backup.");
          return;
        }
        reloadPersonalPrompts();
        render();
        showToast(`Imported ${res.added} prompt(s)${res.skipped ? `, ${res.skipped} duplicate/invalid skipped` : ""}.`);
      } else {
        showToast("Import requires the Android app.");
      }
    } catch {
      showToast("That file is not a valid PromptVault backup.");
    } finally {
      $("importFile").value = "";
    }
  };
  reader.readAsText(file);
}

function setTheme(theme) {
  const normalized = theme === "dark" ? "dark" : "light";
  document.documentElement.dataset.theme = normalized;
  try { localStorage.setItem("promptvault.theme", normalized); } catch {}
  if (window.AndroidBridge && typeof AndroidBridge.setTheme === "function") {
    AndroidBridge.setTheme(normalized);
  }
  const button = $("themeBtn");
  if (button) {
    button.innerHTML = normalized === "dark" ? "☀ <span>Light mode</span>" : "☾ <span>Dark mode</span>";
    button.setAttribute("aria-label", normalized === "dark" ? "Switch to light mode" : "Switch to dark mode");
  }
}

// Bidirectional mobile gestures: swipe right from left edge to open; swipe left anywhere to close.
(function enableSidebarSwipe() {
  const sidebar = $("sidebar");
  let startX = 0;
  let startY = 0;
  let tracking = false;
  let startedOpen = false;

  document.addEventListener("touchstart", (event) => {
    if (innerWidth > 700 || !event.touches.length) return;
    if (!$("modalBackdrop").hidden || !$("previewBackdrop").hidden) return;
    const touch = event.touches[0];
    startedOpen = sidebar.classList.contains("open");
    if (!startedOpen && touch.clientX > 32) {
      tracking = false;
      return;
    }
    startX = touch.clientX;
    startY = touch.clientY;
    tracking = true;
  }, { passive: true });

  document.addEventListener("touchend", (event) => {
    if (!tracking || !event.changedTouches.length) return;
    const dx = event.changedTouches[0].clientX - startX;
    const dy = event.changedTouches[0].clientY - startY;
    if (Math.abs(dx) > 65 && Math.abs(dx) > Math.abs(dy) * 1.25) {
      if (startedOpen && dx < 0) setSidebarOpen(false);
      else if (!startedOpen && dx > 0) setSidebarOpen(true);
    }
    tracking = false;
  }, { passive: true });

  document.addEventListener("touchcancel", () => { tracking = false; }, { passive: true });
})();

// Native hooks
window.__onCommunityReady = (count) => {
  communityReady = true;
  communityDatasetTotal = Number(count || 0);
  updateStatsAndNav();
  if (activeFilter === "community") renderCommunity();
};

window.__refreshFromNative = () => {
  reloadPersonalPrompts();
  render();
};

window.__promptVaultHandleBack = () => {
  if (!$("previewBackdrop").hidden) { closePreviewModal(); return true; }
  if (!$("modalBackdrop").hidden) { closeModal(); return true; }
  if ($("sidebar").classList.contains("open")) { setSidebarOpen(false); return true; }
  return false;
};

// Event listeners
$("brandHome").addEventListener("click", (e) => {
  e.preventDefault();
  activeFilter = "all";
  render();
  if (innerWidth <= 700) setSidebarOpen(false);
});
$("newPromptBtn").addEventListener("click", () => openModal());
$("newPromptBtn2").addEventListener("click", () => openModal());
$("fabNewBtn").addEventListener("click", () => openModal());
$("closeModal").addEventListener("click", closeModal);
$("cancelModal").addEventListener("click", closeModal);
$("modalBackdrop").addEventListener("click", (e) => { if (e.target === $("modalBackdrop")) closeModal(); });
$("promptForm").addEventListener("submit", handleForm);

$("closePreview").addEventListener("click", closePreviewModal);
$("previewBackdrop").addEventListener("click", (e) => { if (e.target === $("previewBackdrop")) closePreviewModal(); });
$("previewCopyBtn").addEventListener("click", () => {
  if (previewCommunityItem) copyText(previewCommunityItem.content);
});
$("previewSaveBtn").addEventListener("click", () => {
  if (!previewCommunityItem) return;
  saveCommunityIds([previewCommunityItem.id]);
  $("previewSaveBtn").disabled = true;
  $("previewSaveBtn").textContent = "Saved in Vault ✓";
});

$("promptGrid").addEventListener("click", (event) => {
  const cBtn = event.target.closest("[data-community-action]");
  if (cBtn) {
    const id = Number(cBtn.dataset.id);
    const action = cBtn.dataset.communityAction;
    if (action === "preview") openPreviewModal(id);
    else if (action === "copy") {
      const full = getFullCommunityPrompt(id);
      if (full) copyText(full.content);
    } else if (action === "save") {
      saveCommunityIds([id]);
    }
    return;
  }
  if (activeFilter !== "community") handleCardAction(event);
});

$("promptGrid").addEventListener("change", (event) => {
  const checkbox = event.target.closest("[data-community-select]");
  if (!checkbox) return;
  const id = Number(checkbox.dataset.communitySelect);
  if (checkbox.checked) selectedCommunity.add(id);
  else selectedCommunity.delete(id);
  updateCommunitySelectionButton();
});

$("searchInput").addEventListener("input", () => {
  clearTimeout(searchDebounce);
  if (activeFilter === "community") {
    searchDebounce = setTimeout(renderCommunity, 120);
  } else {
    render();
  }
});

$("sortSelect").addEventListener("change", () => {
  if (activeFilter === "community") {
    renderCommunity();
  } else {
    render();
  }
});

$("communityFilters").addEventListener("click", (e) => {
  const typeChip = e.target.closest("[data-ctype]");
  if (typeChip) {
    communityType = typeChip.dataset.ctype;
    document.querySelectorAll("#communityFilters [data-ctype]").forEach((el) => {
      el.classList.toggle("active", el.dataset.ctype === communityType);
    });
    renderCommunity();
    return;
  }
  if (e.target.closest("#forDevsChip")) {
    communityForDevs = !communityForDevs;
    $("forDevsChip").classList.toggle("active", communityForDevs);
    renderCommunity();
  }
});

$("selectVisibleBtn").addEventListener("click", () => {
  lastCommunityItems.forEach((p) => {
    if (!p.saved) selectedCommunity.add(p.id);
  });
  renderCommunity();
});

$("importSelectedBtn").addEventListener("click", () => {
  saveCommunityIds(Array.from(selectedCommunity));
});

document.addEventListener("click", (e) => {
  const nav = e.target.closest("[data-filter]");
  if (nav) {
    activeFilter = nav.dataset.filter;
    render();
    if (innerWidth <= 700) setSidebarOpen(false);
  }
});

$("exportBtn").addEventListener("click", exportBackup);
$("importBtn").addEventListener("click", () => $("importFile").click());
$("importFile").addEventListener("change", (e) => {
  if (e.target.files[0]) importBackup(e.target.files[0]);
});

$("menuBtn").addEventListener("click", () => setSidebarOpen(!$("sidebar").classList.contains("open")));
$("sidebarScrim").addEventListener("click", () => setSidebarOpen(false));

$("themeBtn").addEventListener("click", () => {
  setTheme(document.documentElement.dataset.theme === "dark" ? "light" : "dark");
});

document.addEventListener("keydown", (e) => {
  if (e.key === "Escape") {
    if (!$("previewBackdrop").hidden) closePreviewModal();
    else closeModal();
  }
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") {
    e.preventDefault();
    $("searchInput").focus();
  }
});

// Boot
const initialTheme = (window.AndroidBridge && typeof AndroidBridge.getTheme === "function")
  ? AndroidBridge.getTheme()
  : (localStorage.getItem("promptvault.theme") === "light" ? "light" : "dark");
setTheme(initialTheme);
migrateLegacyLocalStorage();
reloadPersonalPrompts();
render();
