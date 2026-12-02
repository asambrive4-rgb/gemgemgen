(() => {
  const DRAFT_KEY = "gemgemgen.pc.promptDraft";
  const THEME_KEY = "gemgemgen.pc.theme";

  let serverSnapshot = null;
  let selectedTargetApp = "gemini";
  let selectedFlowImageCount = 4;
  let repeatDebounceTimer = null;
  let eventSource = null;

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
    dockStatusText: document.getElementById("dock-status-text")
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

    document.addEventListener("keydown", (e) => {
      if (e.ctrlKey && !e.altKey && !e.shiftKey && e.key === "Enter") {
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
