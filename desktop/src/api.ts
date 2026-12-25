import { invoke } from "@tauri-apps/api/core";
import type { LanInfo, Report, SessionView, StartRequest } from "./types";

export const api = {
  getState(): Promise<SessionView> {
    return invoke<SessionView>("get_state");
  },
  startSession(req: StartRequest): Promise<SessionView> {
    return invoke<SessionView>("start_session", { req });
  },
  abandonSession(confirmed: boolean): Promise<SessionView> {
    return invoke<SessionView>("abandon_session", { confirmed });
  },
  getReport(days: 7 | 30, startUtcMs: number, endUtcMs: number): Promise<Report> {
    return invoke<Report>("get_report", { days, startUtcMs, endUtcMs });
  },
  listProcesses(): Promise<string[]> {
    return invoke<string[]>("list_processes");
  },
  getLanInfo(): Promise<LanInfo> {
    return invoke<LanInfo>("get_lan_info");
  },
  refreshPairCode(): Promise<LanInfo> {
    return invoke<LanInfo>("refresh_pair_code");
  },
};

/**
 * Cửa sổ N ngày theo múi giờ local: [đầu ngày cách đây (days-1) ngày, đầu ngày mai).
 * Dùng constructor Date(y, m, d) để xử lý DST thay vì cộng days * 86400000.
 */
export function localDayRange(days: 7 | 30, now = new Date()): { startUtcMs: number; endUtcMs: number } {
  const start = new Date(now.getFullYear(), now.getMonth(), now.getDate() - (days - 1), 0, 0, 0, 0);
  const end = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1, 0, 0, 0, 0);
  return { startUtcMs: start.getTime(), endUtcMs: end.getTime() };
}
