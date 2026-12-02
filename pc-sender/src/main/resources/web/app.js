(() => {
  const DRAFT_KEY = "gemgemgen.pc.promptDraft";
  const THEME_KEY = "gemgemgen.pc.theme";

  let serverSnapshot = null;
  let selectedTargetApp = "gemini";
  let selectedFlowImageCount = 4;
  let repeatDebounceTimer = null;
  let eventSource = null;
  let selectedAccountGroup = "MAIN";
  let selectedFormGroup = "MAIN";
  let selectedImportMode = "MERGE";
  let editingAccountId = null;
  let pendingDeleteAccountId = null;
  let modalTransientNotice = null;

  const el = {
    themeToggleBtn: document.getElementById("theme-toggle-btn"),
    themeToggleLabel: document.getElementById("theme-toggle-label"),
    shutdownBtn: document.getElementById("shutdown-btn"),
    offlineBanner: document.getElementById("server-offline-banner"),
    noticeBanner: document.getElementById("notice-banner"),
    noticeText: document.getElementById("notice-text"),
    noticeDismissBtn: document.getElementById("notice-dismiss-btn"),
    connectionPill: document.getElementById("connection-pill"),
    connectionMessage: document.getElementById("connection-message"),
    refreshBtn: document.getElementById("refresh-devices-btn"),
    refreshSpinner: document.getElementById("refresh-spinner"),
    manualToggleBtn: document.getElementById("manual-toggle-btn"),
    manualDrawer: document.getElementById("manual-drawer"),
    manualForm: document.getElementById("manual-connect-form"),
    manualInput: document.getElementById("manual-address-input"),
    manualSubmitBtn: document.getElementById("manual-connect-submit"),
    manualError: document.getElementById("manual-error-text"),
    deviceList: document.getElementById("device-list"),
    targetAppGroup: document.getElementById("target-app-group"),
    flowCountGroup: document.getElementById("flow-count-group"),
    promptInput: document.getElementById("prompt-input"),
    charCountLabel: document.getElementById("char-count-label"),
    clearPromptBtn: document.getElementById("clear-prompt-btn"),
    runStopBtn: document.getElementById("run-stop-btn"),
    runStopIcon: document.getElementById("run-stop-icon"),
    runStopLabel: document.getElementById("run-stop-label"),
    repeatDecBtn: document.getElementById("repeat-dec-btn"),
    repeatInput: document.getElementById("repeat-input"),
    repeatIncBtn: document.getElementById("repeat-inc-btn"),
    dockStatusDot: document.getElementById("dock-status-dot"),
    progressBadge: document.getElementById("progress-badge"),
    runningAppBadge: document.getElementById("running-app-badge"),
    dockStatusText: document.getElementById("dock-status-text"),
    cleanMemoryBtn: document.getElementById("clean-memory-btn"),
    cleanMemorySpinner: document.getElementById("clean-memory-spinner"),
    cleanMemoryLabel: document.getElementById("clean-memory-label"),
    openAccountsBtn: document.getElementById("open-accounts-btn"),
    switchAccountSpinner: document.getElementById("switch-account-spinner"),
    openAccountsLabel: document.getElementById("open-accounts-label"),
    activeAccountBadge: document.getElementById("active-account-badge"),
    maintenanceStatusRow: document.getElementById("maintenance-status-row"),
    maintenanceStatusDot: document.getElementById("maintenance-status-dot"),
    maintenanceStatusText: document.getElementById("maintenance-status-text"),
    accountsModal: document.getElementById("accounts-modal"),
    accountsListView: document.getElementById("accounts-list-view"),
    accountsFormView: document.getElementById("accounts-form-view"),
    accountsDeviceHint: document.getElementById("accounts-device-hint"),
    accountsCloseBtn: document.getElementById("accounts-close-btn"),
    openAddAccountBtn: document.getElementById("open-add-account-btn"),
    exportAccountsBtn: document.getElementById("export-accounts-btn"),
    toggleImportBtn: document.getElementById("toggle-import-btn"),
    accountsImportPanel: document.getElementById("accounts-import-panel"),
    importModeGroup: document.getElementById("import-mode-group"),
    chooseImportFileBtn: document.getElementById("choose-import-file-btn"),
    accountsImportFile: document.getElementById("accounts-import-file"),
    accountsImportFeedback: document.getElementById("accounts-import-feedback"),
    accountsModalStatus: document.getElementById("accounts-modal-status"),
    tabGroupMain: document.getElementById("tab-group-main"),
    tabGroupSub: document.getElementById("tab-group-sub"),
    accountsListContainer: document.getElementById("accounts-list-container"),
    accountFormTitle: document.getElementById("account-form-title"),
    accountFormBackBtn: document.getElementById("account-form-back-btn"),
    accountForm: document.getElementById("account-form"),
    formGroupSelector: document.getElementById("form-group-selector"),
    accountAliasInput: document.getElementById("account-alias-input"),
    accountEmailInput: document.getElementById("account-email-input"),
    accountFormError: document.getElementById("account-form-error"),
    accountFormCancelBtn: document.getElementById("account-form-cancel-btn"),
    accountFormSubmitBtn: document.getElementById("account-form-submit-btn")
  };

  function init() {
    restoreLocalDraftAndTheme();
    bindEvents();
    connectEvents();
    fetchInitialState();
  }

  function restoreLocalDraftAndTheme() {
    const savedTheme = localStorage.getItem(THEME_KEY);
    if (savedTheme === "dark" || savedTheme === "light") {
      applyTheme(savedTheme);
    }
    const savedDraft = localStorage.getItem(DRAFT_KEY);
    if (savedDraft !== null) {
      el.promptInput.value = savedDraft;
      updateCharCount();
    }
  }

  function applyTheme(theme) {
    const normalized = theme === "dark" ? "dark" : "light";
    document.documentElement.setAttribute("data-theme", normalized);
    el.themeToggleLabel.textContent = normalized === "dark" ? "라이트" : "다크";
    localStorage.setItem(THEME_KEY, normalized);
  }

  function bindEvents() {
    el.themeToggleBtn.addEventListener("click", async () => {
      const current = document.documentElement.getAttribute("data-theme") || "light";
      const next = current === "dark" ? "light" : "dark";
      applyTheme(next);
      await postJson("/api/preferences", { themeMode: next });
    });

    el.shutdownBtn.addEventListener("click", async () => {
      const res = await postJson("/api/server/shutdown", {});
      if (res.ok) {
        showInlineNotice("info", "PC 송신기 서버를 종료했습니다. 창을 닫으셔도 됩니다.");
        if (eventSource) {
          eventSource.close();
          eventSource = null;
        }
      }
    });

    el.noticeDismissBtn.addEventListener("click", async () => {
      el.noticeBanner.classList.add("hidden");
      await postJson("/api/notice/dismiss", {});
    });

    el.refreshBtn.addEventListener("click", async () => {
      el.refreshBtn.disabled = true;
      el.refreshSpinner.classList.remove("hidden");
      await postJson("/api/devices/refresh", {});
    });

    el.manualToggleBtn.addEventListener("click", () => {
      const willOpen = el.manualDrawer.classList.contains("hidden");
      setManualDrawerOpen(willOpen);
    });

    el.manualForm.addEventListener("submit", async (e) => {
      e.preventDefault();
      el.manualError.classList.add("hidden");
      const address = el.manualInput.value.trim();
      if (!address) {
        showManualError("수신 기기의 IP 주소를 입력해주세요.");
        return;
      }
      el.manualSubmitBtn.disabled = true;
      const res = await postJson("/api/devices/manual", { address });
      el.manualSubmitBtn.disabled = false;
      if (!res.ok) {
        showManualError(res.message || "연결에 실패했습니다.");
      } else {
        el.manualInput.value = "";
        setManualDrawerOpen(false);
      }
    });

    el.promptInput.addEventListener("input", () => {
      localStorage.setItem(DRAFT_KEY, el.promptInput.value);
      updateCharCount();
      updateRunButtonAvailability();
    });

    el.clearPromptBtn.addEventListener("click", () => {
      el.promptInput.value = "";
      localStorage.setItem(DRAFT_KEY, "");
      updateCharCount();
      updateRunButtonAvailability();
      el.promptInput.focus();
    });

    el.runStopBtn.addEventListener("click", () => {
      if (isAutomationRunning()) {
        stopAutomation();
      } else {
        startAutomation();
      }
    });

    el.repeatDecBtn.addEventListener("click", () => adjustRepeatCount(-1));
    el.repeatIncBtn.addEventListener("click", () => adjustRepeatCount(1));

    el.repeatInput.addEventListener("input", () => {
      clearTimeout(repeatDebounceTimer);
      repeatDebounceTimer = setTimeout(() => {
        commitRepeatCount(false);
      }, 280);
    });

    el.repeatInput.addEventListener("change", () => {
      clearTimeout(repeatDebounceTimer);
      commitRepeatCount(true);
    });

    el.cleanMemoryBtn.addEventListener("click", requestCleanMemory);
    el.openAccountsBtn.addEventListener("click", openAccountsModal);
    el.accountsCloseBtn.addEventListener("click", closeAccountsModal);
    el.accountsModal.addEventListener("click", (e) => {
      if (e.target === el.accountsModal) {
        closeAccountsModal();
      }
    });

    el.openAddAccountBtn.addEventListener("click", () => openAccountForm(null));
    el.accountFormBackBtn.addEventListener("click", showAccountsListView);
    el.accountFormCancelBtn.addEventListener("click", showAccountsListView);

    el.tabGroupMain.addEventListener("click", () => selectAccountGroupTab("MAIN"));
    el.tabGroupSub.addEventListener("click", () => selectAccountGroupTab("SUB"));

    el.formGroupSelector.querySelectorAll("[data-form-group]").forEach((btn) => {
      btn.addEventListener("click", () => {
        setFormGroup(btn.getAttribute("data-form-group") || "MAIN");
      });
    });

    el.toggleImportBtn.addEventListener("click", () => {
      const willOpen = el.accountsImportPanel.classList.contains("hidden");
      setImportPanelOpen(willOpen);
    });

    el.importModeGroup.querySelectorAll("[data-import-mode]").forEach((btn) => {
      btn.addEventListener("click", () => {
        setImportMode(btn.getAttribute("data-import-mode") || "MERGE");
      });
    });

    el.chooseImportFileBtn.addEventListener("click", () => {
      el.accountsImportFile.click();
    });

    el.accountsImportFile.addEventListener("change", async (e) => {
      const file = e.target.files?.[0];
      el.accountsImportFile.value = "";
      if (!file) return;
      await handleImportFile(file);
    });

    el.exportAccountsBtn.addEventListener("click", exportAccountsJson);
    el.accountForm.addEventListener("submit", submitAccountForm);

    document.addEventListener("keydown", (e) => {
      if (e.ctrlKey && !e.altKey && !e.shiftKey && e.key === "Enter") {
        if (isAccountsModalOpen()) return;
        if (!isAutomationRunning() && canStartNow()) {
          e.preventDefault();
          startAutomation();
        }
        return;
      }
      if (e.ctrlKey && e.shiftKey && (e.key === "X" || e.key === "x")) {
        if (isAutomationRunning()) {
          e.preventDefault();
          stopAutomation();
        }
        return;
      }
      if (e.key === "Escape") {
        if (isAccountsModalOpen()) {
          e.preventDefault();
          if (!el.accountsFormView.classList.contains("hidden")) {
            showAccountsListView();
          } else {
            closeAccountsModal();
          }
          return;
        }
        if (!el.manualDrawer.classList.contains("hidden")) {
          e.preventDefault();
          setManualDrawerOpen(false);
          return;
        }
        if (isAutomationRunning()) {
          e.preventDefault();
          stopAutomation();
        }
        return;
      }
      if (e.altKey && !e.ctrlKey && (e.key === "ArrowUp" || e.key === "ArrowDown")) {
        e.preventDefault();
        adjustRepeatCount(e.key === "ArrowUp" ? 1 : -1);
      }
    });
  }

  function setManualDrawerOpen(open) {
    el.manualDrawer.classList.toggle("hidden", !open);
    el.manualToggleBtn.setAttribute("aria-expanded", String(open));
    el.manualError.classList.add("hidden");
    if (open) {
      el.manualInput.focus();
    }
  }

  function showManualError(message) {
    el.manualError.textContent = message;
    el.manualError.classList.remove("hidden");
  }

  function updateCharCount() {
    el.charCountLabel.textContent = `${el.promptInput.value.length}자`;
  }

  function clampRepeat(value) {
    const min = serverSnapshot?.metadata?.minRepeatCount ?? 1;
    const max = serverSnapshot?.metadata?.maxRepeatCount ?? 999;
    const def = serverSnapshot?.metadata?.defaultRepeatCount ?? 10;
    const num = Number.parseInt(String(value), 10);
    if (Number.isNaN(num)) return def;
    return Math.max(min, Math.min(max, num));
  }

  async function adjustRepeatCount(delta) {
    const current = clampRepeat(el.repeatInput.value);
    const next = clampRepeat(current + delta);
    el.repeatInput.value = String(next);
    await sendRepeatCount(next);
  }

  async function commitRepeatCount(forceRewrite) {
    const raw = el.repeatInput.value.trim();
    if (!raw && !forceRewrite) return;
    const next = clampRepeat(raw);
    if (forceRewrite) {
      el.repeatInput.value = String(next);
    }
    await sendRepeatCount(next);
  }

  async function sendRepeatCount(count) {
    const res = await postJson("/api/automation/repeat-count", { repeatCount: count });
    if (!res.ok && res.message) {
      showInlineNotice("error", res.message);
    }
  }

  async function startAutomation() {
    if (!canStartNow()) return;
    const prompt = el.promptInput.value;
    const repeatCount = clampRepeat(el.repeatInput.value);
    el.repeatInput.value = String(repeatCount);
    const res = await postJson("/api/automation/start", {
      prompt,
      repeatCountText: String(repeatCount),
      targetApp: selectedTargetApp,
      flowImageCount: selectedFlowImageCount
    });
    if (!res.ok && res.message) {
      showInlineNotice("error", res.message);
    }
  }

  async function stopAutomation() {
    const res = await postJson("/api/automation/stop", {});
    if (!res.ok && res.message) {
      showInlineNotice("error", res.message);
    }
  }

  async function fetchInitialState() {
    try {
      const res = await fetch("/api/state", { cache: "no-store" });
      if (res.ok) {
        const snap = await res.json();
        renderSnapshot(snap);
      }
    } catch (_) {
      // SSE가 연결되면 복구됨
    }
  }

  function connectEvents() {
    if (eventSource) {
      eventSource.close();
    }
    eventSource = new EventSource("/api/events");
    eventSource.addEventListener("state", (event) => {
      el.offlineBanner.classList.add("hidden");
      try {
        const snap = JSON.parse(event.data);
        renderSnapshot(snap);
      } catch (_) {}
    });
    eventSource.onopen = () => {
      el.offlineBanner.classList.add("hidden");
    };
    eventSource.onerror = () => {
      el.offlineBanner.classList.remove("hidden");
    };
  }

  function renderSnapshot(snap) {
    const hadSnapshot = serverSnapshot !== null;
    serverSnapshot = snap;

    if (!hadSnapshot && snap.preferences) {
      if (!localStorage.getItem(THEME_KEY) && snap.preferences.themeMode) {
        applyTheme(snap.preferences.themeMode);
      }
      selectedTargetApp = snap.preferences.targetApp || "gemini";
      selectedFlowImageCount = snap.preferences.flowImageCount || 4;
      if (document.activeElement !== el.repeatInput && snap.preferences.repeatCountText) {
        el.repeatInput.value = String(clampRepeat(snap.preferences.repeatCountText));
      }
    }

    if (snap.automationState?.kind === "running") {
      if (document.activeElement !== el.repeatInput) {
        const liveTotal = snap.automationState.totalCount ?? snap.activeRepeatCount;
        if (liveTotal != null) {
          el.repeatInput.value = String(liveTotal);
        }
      }
    }

    el.refreshBtn.disabled = Boolean(snap.isRefreshing);
    el.refreshSpinner.classList.toggle("hidden", !snap.isRefreshing);

    renderConnectionHeader(snap);
    renderDeviceList(snap);
    renderTargetSelectors(snap);
    renderNotice(snap.notice);
    renderQuickTools(snap);
    renderAccountsModal(snap);
    renderDock(snap);
  }

  function renderConnectionHeader(snap) {
    const status = snap.connectionStatus || "OFFLINE";
    el.connectionPill.className = `status-pill ${status.toLowerCase()}`;
    el.connectionPill.textContent = statusLabel(status);
    el.connectionMessage.textContent = snap.connectionMessage || "";
  }

  function renderDeviceList(snap) {
    const list = snap.devices || [];
    el.deviceList.innerHTML = "";
    if (list.length === 0) {
      const empty = document.createElement("div");
      empty.className = "device-empty";
      empty.textContent = "같은 Wi-Fi에서 수신 모드를 켠 안드로이드 기기를 찾고 있습니다. 보이지 않으면 [수동 연결]로 IP를 입력하세요.";
      el.deviceList.appendChild(empty);
      return;
    }

    for (const dev of list) {
      const isSelected = dev.id === snap.selectedDeviceId;
      const item = document.createElement("div");
      item.className = `device-item${isSelected ? " selected" : ""}`;
      item.setAttribute("role", "radio");
      item.setAttribute("aria-checked", String(isSelected));
      item.tabIndex = 0;

      const main = document.createElement("div");
      main.className = "device-main";

      const nameRow = document.createElement("div");
      nameRow.className = "device-name-row";

      const dot = document.createElement("span");
      dot.className = `device-dot ${dev.status.toLowerCase()}`;

      const name = document.createElement("span");
      name.className = "device-name";
      name.textContent = dev.displayName;

      nameRow.append(dot, name);

      const sub = document.createElement("span");
      sub.className = "device-sub";
      sub.textContent = `${dev.host}:${dev.port}${dev.source === "MANUAL" ? " · 수동" : ""}`;

      main.append(nameRow, sub);

      const right = document.createElement("div");
      right.className = "device-right";

      const badge = document.createElement("span");
      if (dev.isRunning) {
        badge.className = "device-badge running";
        badge.textContent = "실행 중";
      } else {
        badge.className = `device-badge ${dev.status === "CONNECTED" ? "connected" : ""}`;
        badge.textContent = statusLabel(dev.status);
      }
      right.appendChild(badge);

      if (dev.source === "MANUAL" || dev.status === "OFFLINE") {
        const removeBtn = document.createElement("button");
        removeBtn.type = "button";
        removeBtn.className = "device-remove-btn";
        removeBtn.title = "목록에서 제거";
        removeBtn.setAttribute("aria-label", `${dev.displayName} 목록에서 제거`);
        removeBtn.textContent = "×";
        removeBtn.addEventListener("click", async (ev) => {
          ev.stopPropagation();
          await fetch(`/api/devices/manual?deviceId=${encodeURIComponent(dev.id)}`, {
            method: "DELETE"
          });
        });
        right.appendChild(removeBtn);
      }

      item.append(main, right);
      const handleSelect = async () => {
        if (!isSelected || dev.status !== "CONNECTED") {
          await postJson("/api/devices/select", { deviceId: dev.id });
        }
      };
      item.addEventListener("click", handleSelect);
      item.addEventListener("keydown", (ev) => {
        if (ev.key === "Enter" || ev.key === " ") {
          ev.preventDefault();
          handleSelect();
        }
      });

      el.deviceList.appendChild(item);
    }
  }

  function renderTargetSelectors(snap) {
    const apps = snap.metadata?.targetApps || [
      { value: "gemini", label: "Gemini" },
      { value: "chatgpt", label: "ChatGPT" },
      { value: "flow", label: "Flow" }
    ];
    el.targetAppGroup.innerHTML = "";
    for (const app of apps) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = `segment-pill${selectedTargetApp === app.value ? " active" : ""}`;
      btn.textContent = app.label;
      btn.setAttribute("role", "radio");
      btn.setAttribute("aria-checked", String(selectedTargetApp === app.value));
      btn.addEventListener("click", async () => {
        selectedTargetApp = app.value;
        renderTargetSelectors(snap);
        await postJson("/api/preferences", { targetApp: selectedTargetApp });
      });
      el.targetAppGroup.appendChild(btn);
    }

    const showFlowCounts = selectedTargetApp === "flow";
    el.flowCountGroup.classList.toggle("hidden", !showFlowCounts);
    if (showFlowCounts) {
      const options = snap.metadata?.flowImageCountOptions || [1, 2, 3, 4];
      el.flowCountGroup.innerHTML = "";
      for (const count of options) {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = `segment-pill${selectedFlowImageCount === count ? " active" : ""}`;
        btn.textContent = `${count}장`;
        btn.setAttribute("role", "radio");
        btn.setAttribute("aria-checked", String(selectedFlowImageCount === count));
        btn.addEventListener("click", async () => {
          selectedFlowImageCount = count;
          renderTargetSelectors(snap);
          await postJson("/api/preferences", { flowImageCount: selectedFlowImageCount });
        });
        el.flowCountGroup.appendChild(btn);
      }
    }
  }

  function renderNotice(notice) {
    if (!notice || !notice.message) {
      el.noticeBanner.classList.add("hidden");
      return;
    }
    const kind = (notice.kind || "INFO").toLowerCase();
    el.noticeBanner.className = `notice-banner ${kind}`;
    el.noticeText.textContent = notice.message;
    el.noticeBanner.classList.remove("hidden");
  }

  function showInlineNotice(kind, message) {
    el.noticeBanner.className = `notice-banner ${kind}`;
    el.noticeText.textContent = message;
    el.noticeBanner.classList.remove("hidden");
  }

  function isAccountsModalOpen() {
    return !el.accountsModal.classList.contains("hidden");
  }

  function getAccountDisplayLabel(account, indexFallback = 0) {
    const alias = (account.alias || "").trim();
    if (alias) return alias;
    const email = (account.email || "").trim();
    const localPart = email.split("@")[0]?.trim();
    if (localPart) return localPart;
    return `계정 ${(account.sortOrder ?? indexFallback) + 1}`;
  }

  function getSelectedDevice(snap) {
    if (!snap || !snap.selectedDeviceId) return null;
    return (snap.devices || []).find((d) => d.id === snap.selectedDeviceId) || null;
  }

  async function requestCleanMemory() {
    const res = await postJson("/api/maintenance/clean-memory", {});
    if (!res.ok && res.message) {
      showInlineNotice("error", res.message);
    }
  }

  function openAccountsModal() {
    modalTransientNotice = null;
    pendingDeleteAccountId = null;
    const snap = serverSnapshot;
    const activeId = snap?.activeGeminiAccountId;
    const activeAcc = (snap?.geminiAccounts || []).find((a) => a.id === activeId);
    if (activeAcc && (activeAcc.group === "MAIN" || activeAcc.group === "SUB")) {
      selectedAccountGroup = activeAcc.group;
    }
    showAccountsListView();
    setImportPanelOpen(false);
    el.accountsModal.classList.remove("hidden");
    if (snap) renderAccountsModal(snap);
  }

  function closeAccountsModal() {
    el.accountsModal.classList.add("hidden");
    pendingDeleteAccountId = null;
    modalTransientNotice = null;
  }

  function showAccountsListView() {
    editingAccountId = null;
    el.accountFormError.classList.add("hidden");
    el.accountsFormView.classList.add("hidden");
    el.accountsListView.classList.remove("hidden");
  }

  function openAccountForm(account) {
    editingAccountId = account ? account.id : null;
    el.accountFormTitle.textContent = account ? "계정 수정" : "계정 추가";
    el.accountAliasInput.value = account ? (account.alias || "") : "";
    el.accountEmailInput.value = account ? (account.email || "") : "";
    setFormGroup(account ? (account.group || "MAIN") : selectedAccountGroup);
    el.accountFormError.classList.add("hidden");
    el.accountsListView.classList.add("hidden");
    el.accountsFormView.classList.remove("hidden");
    el.accountAliasInput.focus();
  }

  function selectAccountGroupTab(group) {
    selectedAccountGroup = group === "SUB" ? "SUB" : "MAIN";
    pendingDeleteAccountId = null;
    if (serverSnapshot) renderAccountsModal(serverSnapshot);
  }

  function setFormGroup(group) {
    selectedFormGroup = group === "SUB" ? "SUB" : "MAIN";
    el.formGroupSelector.querySelectorAll("[data-form-group]").forEach((btn) => {
      const active = btn.getAttribute("data-form-group") === selectedFormGroup;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-checked", String(active));
    });
  }

  function setImportPanelOpen(open) {
    el.accountsImportPanel.classList.toggle("hidden", !open);
    el.toggleImportBtn.setAttribute("aria-expanded", String(open));
    el.accountsImportFeedback.classList.add("hidden");
  }

  function setImportMode(mode) {
    selectedImportMode = mode === "REPLACE" ? "REPLACE" : "MERGE";
    el.importModeGroup.querySelectorAll("[data-import-mode]").forEach((btn) => {
      const active = btn.getAttribute("data-import-mode") === selectedImportMode;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-checked", String(active));
    });
  }

  async function submitAccountForm(e) {
    e.preventDefault();
    el.accountFormError.classList.add("hidden");
    el.accountFormSubmitBtn.disabled = true;
    const payload = {
      alias: el.accountAliasInput.value,
      email: el.accountEmailInput.value,
      group: selectedFormGroup
    };
    const res = editingAccountId
      ? await postJson("/api/accounts/update", { accountId: editingAccountId, ...payload })
      : await postJson("/api/accounts/add", payload);
    el.accountFormSubmitBtn.disabled = false;
    if (!res.ok) {
      el.accountFormError.textContent = res.message || "계정을 저장하지 못했습니다.";
      el.accountFormError.classList.remove("hidden");
      return;
    }
    selectedAccountGroup = selectedFormGroup;
    modalTransientNotice = {
      kind: "success",
      message: editingAccountId ? "계정 정보를 수정했습니다." : "새 계정을 등록했습니다."
    };
    showAccountsListView();
    if (serverSnapshot) renderAccountsModal(serverSnapshot);
  }

  async function exportAccountsJson() {
    el.exportAccountsBtn.disabled = true;
    try {
      const res = await fetch("/api/accounts/export", { cache: "no-store" });
      if (!res.ok) {
        modalTransientNotice = { kind: "error", message: "계정 목록을 내보내지 못했습니다." };
        if (serverSnapshot) renderAccountsModal(serverSnapshot);
        return;
      }
      const text = await res.text();
      const blob = new Blob([text], { type: "application/json;charset=utf-8" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      const now = new Date();
      const stamp = `${now.getFullYear()}${String(now.getMonth() + 1).padStart(2, "0")}${String(now.getDate()).padStart(2, "0")}`;
      a.href = url;
      a.download = `gemgemgen-gemini-accounts-${stamp}.json`;
      document.body.appendChild(a);
      a.click();
      a.remove();
      URL.revokeObjectURL(url);
      modalTransientNotice = { kind: "success", message: "계정 목록을 JSON 파일로 내보냈습니다." };
      if (serverSnapshot) renderAccountsModal(serverSnapshot);
    } catch (_) {
      modalTransientNotice = { kind: "error", message: "계정 목록 내보내기 중 오류가 발생했습니다." };
      if (serverSnapshot) renderAccountsModal(serverSnapshot);
    } finally {
      el.exportAccountsBtn.disabled = false;
    }
  }

  async function handleImportFile(file) {
    el.chooseImportFileBtn.disabled = true;
    try {
      const rawJson = await file.text();
      const res = await postJson("/api/accounts/import", {
        rawJson,
        mode: selectedImportMode
      });
      el.accountsImportFeedback.textContent = res.message || (res.ok ? "가져오기를 완료했습니다." : "가져오기에 실패했습니다.");
      el.accountsImportFeedback.className = `inline-feedback ${res.ok ? "success" : "error"}`;
      if (res.ok) {
        modalTransientNotice = { kind: "success", message: res.message };
        if (serverSnapshot) renderAccountsModal(serverSnapshot);
      }
    } catch (_) {
      el.accountsImportFeedback.textContent = "선택한 파일을 읽지 못했습니다.";
      el.accountsImportFeedback.className = "inline-feedback error";
    } finally {
      el.chooseImportFileBtn.disabled = false;
    }
  }

  function renderQuickTools(snap) {
    const connected = snap.connectionStatus === "CONNECTED";
    const running = snap.automationState?.kind === "running";
    const m = snap.maintenance || {};
    const isBusy = Boolean(m.isBusy);
    const isCleaning = isBusy && m.operation === "CLEAN_MEMORY";
    const isSwitching = isBusy && m.operation === "SWITCH_ACCOUNT";
    const isScheduled = Boolean(m.isMemoryCleanupScheduled);

    el.cleanMemorySpinner.classList.toggle("hidden", !isCleaning);
    el.cleanMemoryBtn.disabled = !connected || isBusy;
    if (isCleaning) {
      el.cleanMemoryBtn.className = "quick-tool-btn soft";
      el.cleanMemoryLabel.textContent = "메모리 정리 중...";
    } else if (isScheduled) {
      el.cleanMemoryBtn.className = "quick-tool-btn scheduled";
      el.cleanMemoryLabel.textContent = "정리 예약됨 ✓";
    } else if (running) {
      el.cleanMemoryBtn.className = "quick-tool-btn neutral";
      el.cleanMemoryLabel.textContent = "종료 후 정리 예약";
    } else {
      el.cleanMemoryBtn.className = "quick-tool-btn neutral";
      el.cleanMemoryLabel.textContent = "메모리 정리";
    }

    el.switchAccountSpinner.classList.toggle("hidden", !isSwitching);
    el.openAccountsBtn.className = isSwitching ? "quick-tool-btn soft" : "quick-tool-btn neutral";
    el.openAccountsLabel.textContent = isSwitching ? "계정 전환 중" : "계정 전환";

    const accounts = snap.geminiAccounts || [];
    const activeAccount = accounts.find((a) => a.id === snap.activeGeminiAccountId);
    if (activeAccount) {
      el.activeAccountBadge.textContent = getAccountDisplayLabel(activeAccount);
      el.activeAccountBadge.classList.remove("hidden");
    } else {
      el.activeAccountBadge.classList.add("hidden");
    }

    const msg = (m.message || "").trim();
    if (!msg) {
      el.maintenanceStatusRow.classList.add("hidden");
      return;
    }
    const outcome = (m.outcome || "IDLE").toLowerCase();
    const dotClass = outcome === "failure" ? "failure" : outcome;
    el.maintenanceStatusDot.className = `status-dot ${dotClass}`;
    el.maintenanceStatusText.className = `maintenance-status-text ${outcome === "failure" ? "error" : outcome}`;
    el.maintenanceStatusText.textContent = msg;
    el.maintenanceStatusRow.classList.remove("hidden");
  }

  function renderAccountsModal(snap) {
    const accounts = snap.geminiAccounts || [];
    if (pendingDeleteAccountId && !accounts.some((a) => a.id === pendingDeleteAccountId)) {
      pendingDeleteAccountId = null;
    }

    const selectedDevice = getSelectedDevice(snap);
    const connected = snap.connectionStatus === "CONNECTED";
    const running = snap.automationState?.kind === "running";
    const m = snap.maintenance || {};
    const isBusy = Boolean(m.isBusy);

    if (connected && selectedDevice) {
      el.accountsDeviceHint.textContent = `대상 기기: ${selectedDevice.displayName} (연결됨)`;
    } else if (selectedDevice) {
      el.accountsDeviceHint.textContent = `${selectedDevice.displayName} 연결 대기 중 · 목록 편집 가능`;
    } else {
      el.accountsDeviceHint.textContent = "연결된 수신 기기 없음 · 목록 편집만 가능";
    }

    const mainAccounts = accounts.filter((a) => (a.group || "MAIN") === "MAIN");
    const subAccounts = accounts.filter((a) => a.group === "SUB");

    el.tabGroupMain.textContent = `메인 (${mainAccounts.length})`;
    el.tabGroupSub.textContent = `서브 (${subAccounts.length})`;
    el.tabGroupMain.classList.toggle("active", selectedAccountGroup === "MAIN");
    el.tabGroupSub.classList.toggle("active", selectedAccountGroup === "SUB");
    el.tabGroupMain.setAttribute("aria-selected", String(selectedAccountGroup === "MAIN"));
    el.tabGroupSub.setAttribute("aria-selected", String(selectedAccountGroup === "SUB"));

    renderModalStatusBanner(snap, connected, running);

    const groupAccounts = selectedAccountGroup === "SUB" ? subAccounts : mainAccounts;
    el.accountsListContainer.innerHTML = "";
    if (groupAccounts.length === 0) {
      const empty = document.createElement("div");
      empty.className = "device-empty";
      empty.textContent = accounts.length === 0
        ? "등록된 Gemini 계정이 없습니다. [+ 계정 추가] 또는 [가져오기]로 계정을 등록하세요."
        : `${selectedAccountGroup === "MAIN" ? "메인" : "서브"} 그룹에 등록된 계정이 없습니다.`;
      el.accountsListContainer.appendChild(empty);
      return;
    }

    const available = groupAccounts.filter((a) => !a.isExhausted);
    const exhausted = groupAccounts.filter((a) => Boolean(a.isExhausted));

    if (available.length > 0) {
      el.accountsListContainer.appendChild(
        createAccountsSectionHeader(`사용 가능 ${available.length}개`, "원격 전환 바로 실행", false)
      );
      available.forEach((acc, idx) => {
        el.accountsListContainer.appendChild(createAccountCard(acc, idx, snap, connected, running, isBusy));
      });
    }

    if (exhausted.length > 0) {
      el.accountsListContainer.appendChild(
        createAccountsSectionHeader(`소진됨 ${exhausted.length}개`, "복구 또는 직접 전환 가능", true)
      );
      exhausted.forEach((acc, idx) => {
        el.accountsListContainer.appendChild(createAccountCard(acc, idx, snap, connected, running, isBusy));
      });
    }
  }

  function renderModalStatusBanner(snap, connected, running) {
    const m = snap.maintenance || {};
    let kind = "";
    let text = "";

    if (m.operation === "SWITCH_ACCOUNT" && m.isBusy && m.message) {
      kind = "info";
      text = m.message;
    } else if (modalTransientNotice) {
      kind = modalTransientNotice.kind;
      text = modalTransientNotice.message;
    } else if (m.operation === "SWITCH_ACCOUNT" && (m.outcome === "SUCCESS" || m.outcome === "FAILURE") && m.message) {
      kind = m.outcome === "SUCCESS" ? "success" : "error";
      text = m.message;
    } else if (running) {
      kind = "warning";
      text = "자동화 실행 중에는 원격 계정 전환이 제한됩니다. 자동화를 중지하거나 끝난 뒤 시도하세요.";
    } else if (!connected) {
      kind = "warning";
      text = "수신 기기가 연결되면 [전환] 버튼으로 Gemini 앱 계정을 바로 바꿀 수 있습니다.";
    }

    if (!text) {
      el.accountsModalStatus.classList.add("hidden");
      return;
    }
    el.accountsModalStatus.className = `modal-status-banner ${kind}`;
    el.accountsModalStatus.textContent = text;
    el.accountsModalStatus.classList.remove("hidden");
  }

  function createAccountsSectionHeader(title, hint, isExhausted) {
    const row = document.createElement("div");
    row.className = "accounts-section-header";

    const left = document.createElement("span");
    left.className = "accounts-section-title";

    const dot = document.createElement("span");
    dot.className = `accounts-section-dot${isExhausted ? " exhausted" : ""}`;

    const label = document.createElement("span");
    label.textContent = title;
    left.append(dot, label);

    const right = document.createElement("span");
    right.textContent = hint;
    row.append(left, right);
    return row;
  }

  function createAccountCard(account, indexFallback, snap, connected, running, isBusy) {
    const m = snap.maintenance || {};
    const isActive = account.id === snap.activeGeminiAccountId;
    const isSwitchingThis = isBusy && m.operation === "SWITCH_ACCOUNT" && m.targetAccountId === account.id;

    const card = document.createElement("div");
    card.className = `account-card${isActive ? " active" : ""}${account.isExhausted ? " exhausted" : ""}`;

    const top = document.createElement("div");
    top.className = "account-card-top";

    const info = document.createElement("div");
    info.className = "account-info";

    const nameRow = document.createElement("div");
    nameRow.className = "account-name-row";

    const nameSpan = document.createElement("span");
    nameSpan.className = "account-name";
    nameSpan.textContent = getAccountDisplayLabel(account, indexFallback);
    nameRow.appendChild(nameSpan);

    if (isActive) {
      const pill = document.createElement("span");
      pill.className = "account-pill active";
      pill.textContent = "사용 중";
      nameRow.appendChild(pill);
    }
    if (account.isExhausted) {
      const pill = document.createElement("span");
      pill.className = "account-pill exhausted";
      pill.textContent = "소진";
      nameRow.appendChild(pill);
    }

    const emailSpan = document.createElement("span");
    emailSpan.className = "account-email";
    emailSpan.textContent = (account.email || "").trim() || "이메일 미등록 (별칭으로 탐색)";

    info.append(nameRow, emailSpan);
    top.appendChild(info);

    const actions = document.createElement("div");
    actions.className = "account-actions";

    const switchBtn = document.createElement("button");
    switchBtn.type = "button";
    switchBtn.className = "account-action-btn switch";
    switchBtn.disabled = !connected || running || isBusy;
    if (!connected) {
      switchBtn.title = "수신 기기 연결 후 전환할 수 있습니다.";
    } else if (running) {
      switchBtn.title = "자동화 실행 중에는 계정 전환을 할 수 없습니다.";
    } else if (isBusy) {
      switchBtn.title = "다른 유지보수 작업이 진행 중입니다.";
    }
    if (isSwitchingThis) {
      const sp = document.createElement("span");
      sp.className = "btn-spinner";
      sp.setAttribute("aria-hidden", "true");
      const txt = document.createElement("span");
      txt.textContent = "전환 중";
      switchBtn.append(sp, txt);
    } else {
      switchBtn.textContent = "전환";
    }
    switchBtn.addEventListener("click", async () => {
      modalTransientNotice = null;
      const res = await postJson("/api/maintenance/switch-account", { accountId: account.id });
      if (!res.ok && res.message) {
        modalTransientNotice = { kind: "error", message: res.message };
        if (serverSnapshot) renderAccountsModal(serverSnapshot);
      }
    });

    const exhaustedBtn = document.createElement("button");
    exhaustedBtn.type = "button";
    exhaustedBtn.className = "account-action-btn";
    exhaustedBtn.textContent = account.isExhausted ? "복구" : "소진";
    exhaustedBtn.addEventListener("click", async () => {
      modalTransientNotice = null;
      const res = await postJson("/api/accounts/exhausted", {
        accountId: account.id,
        isExhausted: !account.isExhausted
      });
      if (!res.ok && res.message) {
        modalTransientNotice = { kind: "error", message: res.message };
        if (serverSnapshot) renderAccountsModal(serverSnapshot);
      }
    });

    const editBtn = document.createElement("button");
    editBtn.type = "button";
    editBtn.className = "account-action-btn";
    editBtn.textContent = "수정";
    editBtn.addEventListener("click", () => {
      modalTransientNotice = null;
      openAccountForm(account);
    });

    const deleteBtn = document.createElement("button");
    deleteBtn.type = "button";
    deleteBtn.className = "account-action-btn danger";
    deleteBtn.textContent = "삭제";
    deleteBtn.addEventListener("click", () => {
      pendingDeleteAccountId = pendingDeleteAccountId === account.id ? null : account.id;
      if (serverSnapshot) renderAccountsModal(serverSnapshot);
    });

    actions.append(switchBtn, exhaustedBtn, editBtn, deleteBtn);
    card.append(top, actions);

    if (pendingDeleteAccountId === account.id) {
      const confirmBar = document.createElement("div");
      confirmBar.className = "account-confirm-bar";
      const msg = document.createElement("span");
      msg.textContent = "이 계정을 목록에서 삭제할까요?";

      const btnGroup = document.createElement("div");
      btnGroup.className = "account-confirm-actions";

      const cancelDel = document.createElement("button");
      cancelDel.type = "button";
      cancelDel.className = "neutral-chip-btn compact";
      cancelDel.textContent = "취소";
      cancelDel.addEventListener("click", () => {
        pendingDeleteAccountId = null;
        if (serverSnapshot) renderAccountsModal(serverSnapshot);
      });

      const confirmDel = document.createElement("button");
      confirmDel.type = "button";
      confirmDel.className = "account-action-btn danger-solid";
      confirmDel.style.minHeight = "28px";
      confirmDel.textContent = "삭제 확인";
      confirmDel.addEventListener("click", async () => {
        const res = await postJson("/api/accounts/delete", { accountId: account.id });
        pendingDeleteAccountId = null;
        if (!res.ok) {
          modalTransientNotice = { kind: "error", message: res.message || "삭제하지 못했습니다." };
        } else {
          modalTransientNotice = { kind: "info", message: `'${getAccountDisplayLabel(account, indexFallback)}' 계정을 삭제했습니다.` };
        }
        if (serverSnapshot) renderAccountsModal(serverSnapshot);
      });

      btnGroup.append(cancelDel, confirmDel);
      confirmBar.append(msg, btnGroup);
      card.appendChild(confirmBar);
    }

    return card;
  }

  function renderDock(snap) {
    const state = snap.automationState || { kind: "idle" };
    const running = state.kind === "running";

    if (running) {
      el.runStopBtn.className = "cta-btn danger";
      el.runStopBtn.disabled = false;
      el.runStopIcon.textContent = "■";
      el.runStopLabel.textContent = "중지";
    } else {
      el.runStopBtn.className = "cta-btn primary";
      el.runStopIcon.textContent = "▶";
      el.runStopLabel.textContent = "시작";
      updateRunButtonAvailability();
    }

    el.dockStatusDot.className = `status-dot ${state.kind || "idle"}`;

    if (running && state.currentIndex != null && state.totalCount != null) {
      el.progressBadge.textContent = `[${state.currentIndex}/${state.totalCount}]`;
      el.progressBadge.classList.remove("hidden");
    } else {
      el.progressBadge.classList.add("hidden");
    }

    if (running && snap.activeTargetApp) {
      const appObj = (snap.metadata?.targetApps || []).find((a) => a.value === snap.activeTargetApp);
      const appLabel = appObj ? appObj.label : snap.activeTargetApp;
      const flowSuffix = snap.activeTargetApp === "flow" && snap.activeFlowImageCount
        ? ` ${snap.activeFlowImageCount}장`
        : "";
      el.runningAppBadge.textContent = `${appLabel}${flowSuffix}`;
      el.runningAppBadge.classList.remove("hidden");
    } else {
      el.runningAppBadge.classList.add("hidden");
    }

    el.dockStatusText.classList.toggle("error", state.kind === "failure");
    el.dockStatusText.textContent = formatRunStatusText(snap, state);
  }

  function formatRunStatusText(snap, state) {
    switch (state.kind) {
      case "running":
        return state.step || "자동화 실행 중";
      case "success":
        return "자동화가 완료되었습니다.";
      case "stopped":
        return "자동화가 중지되었습니다.";
      case "failure":
        return state.message || "자동화에 실패했습니다.";
      default:
        if (!snap.selectedDeviceId) {
          return "수신 기기를 선택하면 시작할 수 있습니다.";
        }
        if (snap.connectionStatus !== "CONNECTED") {
          return snap.connectionMessage || "수신 기기에 연결하는 중입니다.";
        }
        return "자동화 대기 중";
    }
  }

  function isAutomationRunning() {
    return serverSnapshot?.automationState?.kind === "running";
  }

  function canStartNow() {
    if (!serverSnapshot) return false;
    if (isAutomationRunning()) return false;
    if (serverSnapshot.connectionStatus !== "CONNECTED") return false;
    return el.promptInput.value.trim().length > 0;
  }

  function updateRunButtonAvailability() {
    if (isAutomationRunning()) {
      el.runStopBtn.disabled = false;
    } else {
      el.runStopBtn.disabled = !canStartNow();
    }
  }

  function statusLabel(status) {
    switch (status) {
      case "CONNECTED": return "연결됨";
      case "CONNECTING": return "연결 중";
      case "ONLINE": return "대기 중";
      default: return "연결 끊김";
    }
  }

  async function postJson(url, body) {
    try {
      const res = await fetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body)
      });
      return await res.json();
    } catch (_) {
      return { ok: false, message: "로컬 PC 서버와 통신하지 못했습니다." };
    }
  }

  init();
})();
