import "./style.css";
import { listen } from "@tauri-apps/api/event";
import { api, localDayRange } from "./api";
import type { GuardEvent, LanInfo, OffenderRow, Report, ReportSlice, SessionView, StartRequest } from "./types";

const root = document.querySelector<HTMLDivElement>("#app")!;
const CIRC = 2 * Math.PI * 96;

type Tab = "session" | "report" | "settings";
let tab: Tab = "session";
let view: SessionView | null = null;
let processes: string[] = [];
let selectedTargets = new Set<string>();
let manualTargets = "";
let reportDays: 7 | 30 = 7;
let report: Report | null = null;
let reportLoading = false;
let reportError = "";
let lanInfo: LanInfo | null = null;
let showAbandonModal = false;

const form = {
  task: "",
  durationMinutes: 25,
  gracePeriodSeconds: 30,
  penaltyPoints: 5,
  abandonPenaltyPoints: 20,
};

const PHASE_LABEL: Record<string, string> = {
  IDLE: "Sẵn sàng",
  RUNNING: "Đang tập trung",
  GRACE: "Ân hạn",
  PENALIZED: "Đã bị phạt",
  ABANDONED: "Kết thúc sớm",
  COMPLETED: "Hoàn thành",
};

function esc(value: unknown): string {
  return String(value ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

function fmtClock(ms: number): string {
  const total = Math.max(0, Math.ceil(ms / 1000));
  const m = Math.floor(total / 60).toString().padStart(2, "0");
  const s = (total % 60).toString().padStart(2, "0");
  return `${m}:${s}`;
}

function fmtMinutes(ms: number): string {
  return `${(ms / 60000).toFixed(1)} phút`;
}

function fmtRate(rate: number | null | undefined): string {
  return rate === null || rate === undefined ? "—" : `${(rate * 100).toFixed(1)}%`;
}

function fmtSecs(sec: number): string {
  const s = Math.max(0, Math.ceil(sec));
  return `${Math.floor(s / 60)}:${(s % 60).toString().padStart(2, "0")}`;
}

function showToast(text: string, kind: "warn" | "danger" | "accent" = "accent"): void {
  const wrap = document.querySelector<HTMLDivElement>("#toast-wrap");
  if (!wrap) return;
  const el = document.createElement("div");
  el.className = `toast ${kind}`;
  el.textContent = text;
  wrap.appendChild(el);
  window.setTimeout(() => el.remove(), 5000);
}

let audioCtx: AudioContext | null = null;

function beep(freq: number, seconds: number): void {
  try {
    audioCtx ??= new AudioContext();
    if (audioCtx.state === "suspended") void audioCtx.resume();
    const osc = audioCtx.createOscillator();
    const gain = audioCtx.createGain();
    osc.type = "sine";
    osc.frequency.value = freq;
    gain.gain.setValueAtTime(0.0001, audioCtx.currentTime);
    gain.gain.exponentialRampToValueAtTime(0.16, audioCtx.currentTime + 0.02);
    gain.gain.exponentialRampToValueAtTime(0.0001, audioCtx.currentTime + seconds);
    osc.connect(gain).connect(audioCtx.destination);
    osc.start();
    osc.stop(audioCtx.currentTime + seconds + 0.03);
  } catch {
    // WebAudio có thể bị chặn trước tương tác đầu tiên; bỏ qua an toàn.
  }
}

function phasePillHtml(v: SessionView | null): string {
  const phase = v?.phase ?? "IDLE";
  return `<div id="phase-pill" class="phase-pill phase-${esc(phase)}">
    <span class="phase-dot"></span><span id="phase-text">${esc(PHASE_LABEL[phase] ?? phase)}</span>
  </div>`;
}

function topbarHtml(): string {
  const btn = (id: Tab, label: string) =>
    `<button data-tab="${id}" class="${tab === id ? "active" : ""}">${label}</button>`;
  return `<header class="topbar">
    <div class="brand">
      <div class="brand-mark" aria-hidden="true">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 3 4.5 6v5.4c0 4.7 3.1 8.3 7.5 9.6 4.4-1.3 7.5-4.9 7.5-9.6V6L12 3Z"/>
          <path d="m9 12 2.1 2.1L15.2 10"/>
        </svg>
      </div>
      <div><h1>Local Focus Guard</h1><small>Time-boxer · điểm phạt · báo cáo kỷ luật</small></div>
    </div>
    <nav class="nav">${btn("session", "Phiên học")}${btn("report", "Báo cáo")}${btn("settings", "Cài đặt & LAN")}</nav>
    ${phasePillHtml(view)}
  </header>`;
}

function timerCardHtml(v: SessionView): string {
  return `<div id="timer-card" class="card timer-card phase-${esc(v.phase)}">
    <div class="timer-ring">
      <svg viewBox="0 0 220 220" aria-hidden="true">
        <circle class="timer-track" cx="110" cy="110" r="96"></circle>
        <circle id="timer-progress" class="timer-progress" cx="110" cy="110" r="96"
          stroke-dasharray="${CIRC}" stroke-dashoffset="${CIRC}"></circle>
      </svg>
      <div class="timer-center">
        <div id="timer-value" class="timer-value">${fmtClock(v.remaining_ms)}</div>
        <div class="timer-label">còn lại</div>
      </div>
    </div>
    <h3>${esc(v.task ?? "Phiên tập trung")}</h3>
    <div id="timer-meta" class="timer-meta">${esc(PHASE_LABEL[v.phase] ?? v.phase)} · ${fmtMinutes(v.elapsed_ms)} / ${fmtMinutes(v.duration_ms)}</div>
    <div class="btn-row" style="justify-content:center;margin-top:16px">
      <button id="open-abandon" class="btn danger">Kết thúc sớm</button>
    </div>
  </div>`;
}

function activeSessionHtml(v: SessionView): string {
  const targets = v.allowed_targets.length
    ? v.allowed_targets.map((t) => `<span class="chip selected">${esc(t)}</span>`).join("")
    : `<span class="hint">Chưa chọn app nào — mọi app ngoài hệ thống đều bị coi là xao nhãng.</span>`;
  const phaseNote =
    v.phase === "GRACE"
      ? `<div class="notice warn">Đã phát hiện xao nhãng. Quay lại ứng dụng được phép trước khi hết ân hạn (${fmtSecs(v.grace_period_ms / 1000)}) để không bị trừ điểm.</div>`
      : v.phase === "PENALIZED"
        ? `<div class="notice danger">Đã ghi vi phạm và trừ ${v.penalty_points} điểm. Quay lại ứng dụng hợp lệ liên tục ${fmtSecs(v.clean_return_ms / 1000)} để tắt Guard.</div>`
        : `<div class="notice">Cảnh báo ở giây thứ 10 khi xao nhãng. Hết ${fmtSecs(v.grace_period_ms / 1000)} ân hạn sẽ bị trừ ${v.penalty_points} điểm và minimize cửa sổ vi phạm.</div>`;
  return `<div class="session-layout">
    ${timerCardHtml(v)}
    <div>
      <div class="card">
        <h2>Chính sách phiên</h2>
        <p class="sub">Cấu hình đang áp dụng cho phiên này.</p>
        <div class="metrics" style="grid-template-columns:repeat(2,minmax(0,1fr))">
          <div class="metric"><div class="label">Thời lượng</div><div class="value">${Math.round(v.duration_ms / 60000)}<span style="font-size:13px;color:var(--muted)"> phút</span></div></div>
          <div class="metric"><div class="label">Ân hạn</div><div class="value">${Math.round(v.grace_period_ms / 1000)}<span style="font-size:13px;color:var(--muted)"> giây</span></div></div>
          <div class="metric"><div class="label">Điểm xao nhãng</div><div class="value danger">-${v.penalty_points}</div></div>
          <div class="metric"><div class="label">Kết thúc sớm</div><div class="value danger">-${v.abandon_penalty_points}</div></div>
        </div>
        <div style="margin-top:14px">${phaseNote}</div>
      </div>
      <div class="card">
        <h2>Ứng dụng được phép</h2>
        <p class="sub">Mọi foreground process khác (trừ hệ thống) sẽ kích hoạt Guard.</p>
        <div class="chips">${targets}</div>
        <p class="hint" style="margin-top:12px">Guard: <strong style="color:${v.guard_on ? "var(--danger)" : "var(--muted)"}">${v.guard_on ? "ON" : "off"}</strong></p>
      </div>
    </div>
  </div>`;
}

function processChipsHtml(): string {
  if (!processes.length) {
    return `<span class="hint">Bấm “Tải tiến trình” để chọn nhanh app được phép.</span>`;
  }
  return processes.slice(0, 160).map((name) =>
    `<button type="button" class="chip ${selectedTargets.has(name) ? "selected" : ""}" data-target="${esc(name)}">${esc(name)}</button>`
  ).join("");
}

function startLayoutHtml(): string {
  const v = view;
  const terminal = v !== null && !v.active && (v.phase === "COMPLETED" || v.phase === "ABANDONED");
  const banner = terminal && v !== null
    ? `<div class="notice ${v.phase === "COMPLETED" ? "accent" : "danger"}" style="margin-bottom:16px">
        Phiên trước: <strong>${esc(PHASE_LABEL[v.phase])}</strong> — ${esc(v.task ?? "")}.
        ${v.phase === "ABANDONED" ? `Đã trừ ${v.abandon_penalty_points} điểm kỷ luật.` : "Không có điểm phạt mới."}
      </div>`
    : "";
  return `<div class="grid-2">
    <div>
      ${banner}
      <div class="card onboarding-card">
        <h2>Bắt đầu phiên tập trung</h2>
        <p class="sub">Chọn mục tiêu, thời lượng và ứng dụng được phép dùng.</p>
        <form id="start-form" autocomplete="off">
          <div class="field">
            <label for="f-task">Mục tiêu phiên học</label>
            <input id="f-task" type="text" maxlength="160" placeholder="Ví dụ: Ôn chương 3 Giải tích" value="${esc(form.task)}" />
          </div>
          <div class="field-row three">
            <div class="field"><label for="f-duration">Phút</label><input id="f-duration" type="number" min="1" max="480" value="${form.durationMinutes}" /></div>
            <div class="field"><label for="f-grace">Ân hạn (giây)</label><input id="f-grace" type="number" min="0" max="300" value="${form.gracePeriodSeconds}" /></div>
            <div class="field"><label for="f-penalty">Điểm phạt</label><input id="f-penalty" type="number" min="1" max="1000" value="${form.penaltyPoints}" /></div>
          </div>
          <div class="field">
            <label for="f-abandon">Điểm khi kết thúc sớm</label>
            <input id="f-abandon" type="number" min="1" max="1000" value="${form.abandonPenaltyPoints}" />
          </div>
          <div class="field">
            <label for="f-manual">Ứng dụng được phép (tên .exe, cách nhau bởi dấu phẩy)</label>
            <input id="f-manual" type="text" placeholder="code.exe, firefox.exe, notepad.exe" value="${esc(manualTargets)}" />
          </div>
          <div class="field">
            <label>Chọn nhanh từ danh sách tiến trình</label>
            <div class="chips" id="proc-chips">${processChipsHtml()}</div>
            <div class="btn-row"><button type="button" id="load-procs" class="btn ghost">Tải tiến trình</button></div>
          </div>
          <div class="btn-row">
            <button type="submit" class="btn primary">Bắt đầu phiên</button>
          </div>
          <p class="hint" style="margin-top:10px">Nếu bỏ trống danh sách cho phép, mọi app ngoài hệ thống sẽ bị coi là xao nhãng. Guard không đọc nội dung màn hình hay bàn phím.</p>
        </form>
      </div>
    </div>
    <div>
      <div class="card">
        <h2>Cơ chế hoạt động</h2>
        <p class="sub">Ba lớp bảo vệ giữ bạn trong phiên.</p>
        <div style="display:grid;gap:10px">
          <div class="notice"><strong style="color:var(--text)">1. Phát hiện</strong> — foreground window ngoài danh sách cho phép sẽ vào trạng thái <code>GRACE</code>.</div>
          <div class="notice"><strong style="color:var(--text)">2. Cảnh báo</strong> — sau 10 giây xao nhãng, toast + âm thanh nhắc quay lại.</div>
          <div class="notice"><strong style="color:var(--text)">3. Phạt & Guard</strong> — hết ân hạn: ghi vi phạm, trừ điểm, minimize cửa sổ và bật Guard.</div>
        </div>
      </div>
      <div class="card">
        <h2>Riêng tư & giới hạn</h2>
        <p class="sub">Local-first, dữ liệu nằm trong SQLite trên máy.</p>
        <p class="hint">Không keylog, không đọc nội dung cửa sổ. App chạy quyền admin/UAC hoặc secure desktop có thể không minimize được — sẽ bỏ qua an toàn. Đây là công cụ tự kỷ luật, không chống gian lận tuyệt đối.</p>
      </div>
    </div>
  </div>`;
}

function offenderRowsHtml(rows: OffenderRow[]): string {
  if (!rows.length) return `<div class="empty">Chưa có vi phạm nào trong khoảng thời gian này.</div>`;
  const max = Math.max(1, ...rows.map((r) => r.penalty_points));
  const body = rows.map((r) => `<tr>
    <td><span class="badge ${esc(r.platform)}">${r.platform === "windows" ? "PC" : "Android"}</span></td>
    <td><strong>${esc(r.app_label || r.app_id)}</strong>${r.app_label && r.app_label !== r.app_id ? `<div class="hint">${esc(r.app_id)}</div>` : ""}</td>
    <td class="num">${r.count}</td>
    <td class="num">${r.penalty_points}</td>
    <td class="num">${fmtMinutes(r.distraction_ms)}</td>
    <td style="width:110px"><div class="bar"><span style="width:${Math.max(6, Math.round((r.penalty_points / max) * 100))}%"></span></div></td>
  </tr>`).join("");
  return `<table><thead><tr><th>Nền tảng</th><th>Ứng dụng</th><th class="num">Lần</th><th class="num">Điểm</th><th class="num">Xao nhãng</th><th></th></tr></thead><tbody>${body}</tbody></table>`;
}

function sliceCardHtml(title: string, subtitle: string, s: ReportSlice): string {
  return `<div class="card">
    <div class="section-title" style="margin-top:0"><h2>${esc(title)}</h2><span>${esc(subtitle)}</span></div>
    <div class="metrics" style="grid-template-columns:repeat(4,minmax(0,1fr));margin-bottom:14px">
      <div class="metric"><div class="label">Tập trung</div><div class="value accent">${fmtRate(s.focus_rate)}</div><div class="foot">${fmtMinutes(s.focus_ms)} hợp lệ</div></div>
      <div class="metric"><div class="label">Điểm phạt</div><div class="value ${s.penalty_points > 0 ? "danger" : ""}">${s.penalty_points}</div><div class="foot">tổng bút toán</div></div>
      <div class="metric"><div class="label">Hoàn thành</div><div class="value">${s.completed}</div><div class="foot">tỉ lệ ${fmtRate(s.completion_rate)}</div></div>
      <div class="metric"><div class="label">Kết thúc sớm</div><div class="value ${s.abandoned > 0 ? "warn" : ""}">${s.abandoned}</div><div class="foot">ABANDONED</div></div>
    </div>
    ${offenderRowsHtml(s.top_offenders)}
  </div>`;
}

function reportHtml(): string {
  const controls = `<div style="display:flex;justify-content:space-between;align-items:center;gap:12px;flex-wrap:wrap;margin-bottom:14px">
    <div class="segmented">
      <button data-days="7" class="${reportDays === 7 ? "active" : ""}">7 ngày</button>
      <button data-days="30" class="${reportDays === 30 ? "active" : ""}">30 ngày</button>
    </div>
    <button id="reload-report" class="btn ghost">Làm mới</button>
  </div>`;
  if (reportError) {
    return `${controls}<div class="notice danger">Không tải được báo cáo: ${esc(reportError)}</div>`;
  }
  if (reportLoading && !report) {
    return `${controls}<div class="notice">Đang tổng hợp báo cáo…</div>`;
  }
  if (!report) {
    return `${controls}<div class="empty">Chưa có dữ liệu báo cáo.</div>`;
  }
  const w = report.window;
  const range = `${new Date(w.start_utc_ms).toLocaleDateString("vi-VN")} → ${new Date(w.end_utc_ms - 1).toLocaleDateString("vi-VN")}`;
  return `${controls}
    <div class="hint" style="margin-bottom:12px">Cửa sổ ${w.days} ngày theo múi giờ thiết bị: ${range}. Tỉ lệ tập trung = thời gian RUNNING / (RUNNING + GRACE + PENALIZED) trên các phiên đã kết thúc. Tổng hợp là device-time cộng Desktop + Android.</div>
    <div class="metrics" style="margin-bottom:16px">
      <div class="metric"><div class="label">Tỉ lệ tập trung</div><div class="value accent">${fmtRate(report.overall.focus_rate)}</div><div class="foot">tổng hợp toàn bộ thiết bị</div></div>
      <div class="metric"><div class="label">Tổng điểm phạt</div><div class="value danger">${report.overall.penalty_points}</div><div class="foot">gồm kết thúc sớm</div></div>
      <div class="metric"><div class="label">Phiên hoàn thành</div><div class="value">${report.overall.completed}</div><div class="foot">tỉ lệ ${fmtRate(report.overall.completion_rate)}</div></div>
      <div class="metric"><div class="label">Phiên bỏ dở</div><div class="value warn">${report.overall.abandoned}</div><div class="foot">ABANDONED</div></div>
    </div>
    ${sliceCardHtml("Tổng hợp", "Desktop + Android (device-time)", report.overall)}
    ${sliceCardHtml("Desktop", "Windows 11", report.desktop)}
    ${sliceCardHtml("Android", "Điện thoại", report.android)}
    ${!report.android.completed && !report.android.abandoned && !report.android.top_offenders.length ? `<div class="notice" style="margin-top:12px">Chưa có dữ liệu Android trên máy này. Bật đồng bộ LAN/cloud và chạy phiên trên điện thoại để thấy số liệu tách riêng.</div>` : ""}`;
}

function settingsHtml(): string {
  if (!lanInfo) {
    return `<div class="card"><h2>Đồng bộ LAN</h2><p class="sub">Đang tải thông tin ghép đôi…</p><button id="reload-lan" class="btn ghost">Tải lại</button></div>`;
  }
  return `<div class="grid-2">
    <div class="card">
      <h2>Ghép đôi Android qua LAN</h2>
      <p class="sub">Mở phần Cài đặt trên app Android, nhập IP máy tính và mã bên dưới.</p>
      <div class="code-row">
        <div><div class="pair-code">${esc(lanInfo.code)}</div><div class="hint">Mã hết hạn sau ${fmtSecs(lanInfo.expires_in_sec)}</div></div>
        <div style="text-align:right">
          <button id="refresh-pair" class="btn">Tạo mã mới</button>
          <div class="hint" style="margin-top:6px">Cổng ${lanInfo.port} · ${lanInfo.paired_devices} thiết bị đã ghép</div>
        </div>
      </div>
      <div class="notice" style="margin-top:14px">
        Trên Android: nhập IP LAN của PC này (ví dụ <code>192.168.1.20</code>) và cổng <code>${lanInfo.port}</code>.
        Khi test qua cáp USB, chạy <code>adb reverse tcp:${lanInfo.port} tcp:${lanInfo.port}</code> rồi dùng địa chỉ <code>127.0.0.1</code>.
        Hub chỉ dành cho mạng LAN riêng, không mở ra Internet.
      </div>
    </div>
    <div>
      <div class="card">
        <h2>Đồng bộ đám mây (tùy chọn)</h2>
        <p class="sub">Supabase/REST adapter chưa được cấu hình trong bản local-first này.</p>
        <div class="notice">MVP hoạt động đầy đủ offline và LAN. Outbox SQLite đã sẵn sàng cho cloud; xem tài liệu <code>docs/05-sync-protocol.md</code>.</div>
      </div>
      <div class="card">
        <h2>Dữ liệu & riêng tư</h2>
        <p class="sub">SQLite đặt trong thư mục dữ liệu ứng dụng.</p>
        <p class="hint">Không có dữ liệu nào rời máy nếu bạn không bật LAN/cloud. Báo cáo chỉ đọc dữ liệu đã ghi trong DB local.</p>
      </div>
    </div>
  </div>`;
}

function modalHtml(): string {
  if (!showAbandonModal || !view?.active) return "";
  return `<div class="modal-backdrop" id="abandon-backdrop">
    <div class="modal" role="dialog" aria-modal="true" aria-labelledby="abandon-title">
      <h3 id="abandon-title">Kết thúc sớm phiên học?</h3>
      <p>Phiên sẽ được đánh dấu <strong>ABANDONED</strong> và bạn bị trừ <span class="em">${view.abandon_penalty_points} điểm kỷ luật</span>. Hành động này không thể hoàn tác.</p>
      <div class="btn-row" style="justify-content:flex-end">
        <button id="abandon-cancel" class="btn ghost">Tiếp tục tập trung</button>
        <button id="abandon-confirm" class="btn danger">Kết thúc &amp; trừ ${view.abandon_penalty_points} điểm</button>
      </div>
    </div>
  </div>`;
}

function render(): void {
  const main = tab === "session"
    ? (view?.active ? activeSessionHtml(view) : startLayoutHtml())
    : tab === "report" ? reportHtml() : settingsHtml();
  root.innerHTML = `<div class="app-shell">
    ${topbarHtml()}
    <main id="main">${main}</main>
    <div class="toast-wrap" id="toast-wrap"></div>
    ${modalHtml()}
  </div>`;
  bindEvents();
  updateDynamic(view);
}

function updateDynamic(v: SessionView | null): void {
  const pill = document.querySelector<HTMLElement>("#phase-pill");
  const phase = v?.phase ?? "IDLE";
  if (pill) {
    pill.className = `phase-pill phase-${phase}`;
    const text = pill.querySelector<HTMLElement>("#phase-text");
    if (text) text.textContent = PHASE_LABEL[phase] ?? phase;
  }
  if (!v?.active) return;
  const timer = document.querySelector<HTMLElement>("#timer-value");
  if (timer) timer.textContent = fmtClock(v.remaining_ms);
  const ring = document.querySelector<SVGCircleElement>("#timer-progress");
  if (ring) {
    const frac = v.duration_ms > 0 ? Math.min(1, Math.max(0, v.elapsed_ms / v.duration_ms)) : 0;
    ring.style.strokeDashoffset = String(CIRC * (1 - frac));
  }
  const card = document.querySelector<HTMLElement>("#timer-card");
  if (card) card.className = `card timer-card phase-${phase}`;
  const meta = document.querySelector<HTMLElement>("#timer-meta");
  if (meta) meta.textContent = `${PHASE_LABEL[phase] ?? phase} · ${fmtMinutes(v.elapsed_ms)} / ${fmtMinutes(v.duration_ms)}`;
}

function bindEvents(): void {
  document.querySelectorAll<HTMLButtonElement>("[data-tab]").forEach((el) => {
    el.addEventListener("click", () => openTab(el.dataset.tab as Tab));
  });
  document.querySelectorAll<HTMLButtonElement>("[data-days]").forEach((el) => {
    el.addEventListener("click", () => {
      reportDays = Number(el.dataset.days) === 30 ? 30 : 7;
      report = null;
      render();
      void loadReport();
    });
  });
  document.querySelector<HTMLButtonElement>("#reload-report")?.addEventListener("click", () => {
    report = null;
    reportLoading = true;
    render();
    void loadReport();
  });
  document.querySelector<HTMLButtonElement>("#refresh-pair")?.addEventListener("click", () => {
    void api.refreshPairCode().then((info) => { lanInfo = info; render(); }).catch((e) => showToast(String(e), "danger"));
  });
  document.querySelector<HTMLButtonElement>("#reload-lan")?.addEventListener("click", () => { void loadLan(); });
  document.querySelector<HTMLButtonElement>("#open-abandon")?.addEventListener("click", () => {
    showAbandonModal = true;
    render();
  });
  document.querySelector<HTMLButtonElement>("#abandon-cancel")?.addEventListener("click", () => {
    showAbandonModal = false;
    render();
  });
  document.querySelector<HTMLButtonElement>("#abandon-confirm")?.addEventListener("click", () => {
    void confirmAbandon();
  });
  document.querySelector<HTMLDivElement>("#abandon-backdrop")?.addEventListener("click", (ev) => {
    if (ev.target === ev.currentTarget) { showAbandonModal = false; render(); }
  });
  document.querySelector<HTMLButtonElement>("#load-procs")?.addEventListener("click", () => { void loadProcesses(true); });
  document.querySelectorAll<HTMLButtonElement>("[data-target]").forEach((el) => {
    el.addEventListener("click", () => {
      const name = el.dataset.target ?? "";
      if (!name) return;
      if (selectedTargets.has(name)) selectedTargets.delete(name); else selectedTargets.add(name);
      render();
    });
  });
  bindForm();
}

function bindForm(): void {
  const task = document.querySelector<HTMLInputElement>("#f-task");
  const duration = document.querySelector<HTMLInputElement>("#f-duration");
  const grace = document.querySelector<HTMLInputElement>("#f-grace");
  const penalty = document.querySelector<HTMLInputElement>("#f-penalty");
  const abandon = document.querySelector<HTMLInputElement>("#f-abandon");
  const manual = document.querySelector<HTMLInputElement>("#f-manual");
  task?.addEventListener("input", () => { form.task = task.value; });
  duration?.addEventListener("input", () => { form.durationMinutes = Number(duration.value); });
  grace?.addEventListener("input", () => { form.gracePeriodSeconds = Number(grace.value); });
  penalty?.addEventListener("input", () => { form.penaltyPoints = Number(penalty.value); });
  abandon?.addEventListener("input", () => { form.abandonPenaltyPoints = Number(abandon.value); });
  manual?.addEventListener("input", () => { manualTargets = manual.value; });
  document.querySelector<HTMLFormElement>("#start-form")?.addEventListener("submit", (ev) => {
    ev.preventDefault();
    void submitStart();
  });
}

async function submitStart(): Promise<void> {
  const manual = manualTargets.split(/[,\n]/).map((s) => s.trim().toLowerCase()).filter(Boolean);
  const allowedTargets = Array.from(new Set<string>([...selectedTargets, ...manual]));
  const req: StartRequest = {
    task: form.task.trim(),
    durationMinutes: Number(form.durationMinutes),
    gracePeriodSeconds: Number(form.gracePeriodSeconds),
    penaltyPoints: Number(form.penaltyPoints),
    abandonPenaltyPoints: Number(form.abandonPenaltyPoints),
    allowedTargets,
  };
  if (!req.task) { showToast("Vui lòng nhập mục tiêu phiên học.", "warn"); return; }
  try {
    view = await api.startSession(req);
    selectedTargets.clear();
    manualTargets = "";
    form.task = "";
    showToast("Đã bắt đầu phiên tập trung. Guard đang theo dõi foreground window.", "accent");
    render();
  } catch (err) {
    showToast(String(err), "danger");
  }
}

async function confirmAbandon(): Promise<void> {
  try {
    view = await api.abandonSession(true);
    showAbandonModal = false;
    render();
  } catch (err) {
    showAbandonModal = false;
    showToast(String(err), "danger");
    render();
  }
}

async function refreshState(forceRender = false): Promise<void> {
  try {
    const next = await api.getState();
    const prev = view;
    const structural = !prev
      || prev.active !== next.active
      || prev.phase !== next.phase
      || prev.session_id !== next.session_id
      || prev.guard_on !== next.guard_on
      || prev.revision !== next.revision;
    view = next;
    if (forceRender || (structural && tab === "session")) {
      render();
    } else {
      updateDynamic(next);
    }
  } catch {
    // Lỗi IPC tạm thời: giữ UI hiện tại, thử lại ở nhịp sau.
  }
}

async function loadProcesses(notify = false): Promise<void> {
  try {
    processes = await api.listProcesses();
    if (notify) showToast(`Đã tải ${processes.length} tiến trình.`, "accent");
    if (tab === "session" && !view?.active) render();
  } catch (err) {
    showToast(`Không tải được tiến trình: ${String(err)}`, "danger");
  }
}

async function loadReport(): Promise<void> {
  reportLoading = true;
  reportError = "";
  try {
    const { startUtcMs, endUtcMs } = localDayRange(reportDays);
    report = await api.getReport(reportDays, startUtcMs, endUtcMs);
  } catch (err) {
    reportError = String(err);
  } finally {
    reportLoading = false;
    if (tab === "report") render();
  }
}

async function loadLan(): Promise<void> {
  try {
    lanInfo = await api.getLanInfo();
  } catch (err) {
    showToast(`Không lấy được thông tin LAN: ${String(err)}`, "danger");
  }
  if (tab === "settings") render();
}

function openTab(next: Tab): void {
  tab = next;
  render();
  if (next === "report") { void loadReport(); }
  if (next === "settings") { void loadLan(); }
}

function bindGuardEvents(): void {
  void listen<GuardEvent>("guard-event", (event) => {
    const e = event.payload;
    if (e.kind === "warn") {
      beep(660, 0.18);
      showToast(`Cảnh báo xao nhãng: còn ${Math.ceil((e.grace_left_ms ?? 0) / 1000)} giây ân hạn để quay lại phiên.`, "warn");
    } else if (e.kind === "violation") {
      beep(220, 0.5);
      showToast(`Đã trừ ${e.points ?? 0} điểm — xao nhãng: ${e.app_id ?? "không xác định"}.`, "danger");
    } else if (e.kind === "completed") {
      beep(880, 0.2);
      showToast("Hoàn thành phiên tập trung!", "accent");
    } else if (e.kind === "abandoned") {
      showToast(`Đã kết thúc sớm, trừ ${e.points ?? 0} điểm kỷ luật.`, "danger");
    }
    void refreshState();
  });

  void listen<SessionView>("session-state", (event) => {
    view = event.payload;
    if (tab === "session") render(); else updateDynamic(view);
  });
}

function boot(): void {
  render();
  bindGuardEvents();
  void refreshState(true);
  void loadProcesses();
  window.setInterval(() => {
    void refreshState();
    if (tab === "settings" && lanInfo && lanInfo.expires_in_sec <= 1) void loadLan();
  }, 500);
}

boot();
