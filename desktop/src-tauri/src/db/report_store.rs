use rusqlite::params;

use crate::domain::report::{
    build_report, LedgerRow, OutcomeRow, Report, ReportInput, SegmentRow, ViolationRow,
};

use super::Db;

impl Db {
    pub fn report(&self, days: u8, start_utc_ms: i64, end_utc_ms: i64) -> rusqlite::Result<Report> {
        let mut segments = Vec::new();
        {
            let mut stmt = self.conn.prepare(
                "SELECT f.platform, f.phase, f.started_at_utc_ms, f.ended_at_utc_ms
                 FROM focus_segments f
                 JOIN sessions s ON s.id = f.session_id
                 WHERE s.ended_at_utc_ms >= ?1 AND s.ended_at_utc_ms < ?2
                   AND s.state IN ('COMPLETED','ABANDONED')",
            )?;
            let rows = stmt.query_map(params![start_utc_ms, end_utc_ms], |row| {
                Ok(SegmentRow {
                    platform: row.get(0)?,
                    phase: row.get(1)?,
                    started_at_utc_ms: row.get(2)?,
                    ended_at_utc_ms: row.get(3)?,
                })
            })?;
            for row in rows {
                segments.push(row?);
            }
        }

        let mut ledger = Vec::new();
        {
            let mut stmt = self.conn.prepare(
                "SELECT platform, points FROM penalty_ledger
                 WHERE occurred_at_utc_ms >= ?1 AND occurred_at_utc_ms < ?2",
            )?;
            let rows = stmt.query_map(params![start_utc_ms, end_utc_ms], |row| {
                Ok(LedgerRow {
                    platform: row.get(0)?,
                    points: row.get(1)?,
                })
            })?;
            for row in rows {
                ledger.push(row?);
            }
        }

        let mut violations = Vec::new();
        {
            let mut stmt = self.conn.prepare(
                "SELECT platform, COALESCE(app_id, ''), app_label, distraction_ms, points
                 FROM violations
                 WHERE kind = 'DISTRACTION'
                   AND penalized_at_utc_ms >= ?1 AND penalized_at_utc_ms < ?2",
            )?;
            let rows = stmt.query_map(params![start_utc_ms, end_utc_ms], |row| {
                Ok(ViolationRow {
                    platform: row.get(0)?,
                    app_id: row.get(1)?,
                    app_label: row.get(2)?,
                    distraction_ms: row.get(3)?,
                    points: row.get(4)?,
                })
            })?;
            for row in rows {
                violations.push(row?);
            }
        }

        let mut outcomes = Vec::new();
        {
            let mut stmt = self.conn.prepare(
                "SELECT platform, state FROM sessions
                 WHERE ended_at_utc_ms >= ?1 AND ended_at_utc_ms < ?2
                   AND state IN ('COMPLETED','ABANDONED')",
            )?;
            let rows = stmt.query_map(params![start_utc_ms, end_utc_ms], |row| {
                Ok(OutcomeRow {
                    platform: row.get(0)?,
                    state: row.get(1)?,
                })
            })?;
            for row in rows {
                outcomes.push(row?);
            }
        }

        let input = ReportInput {
            segments,
            ledger,
            violations,
            outcomes,
        };
        Ok(build_report(days, start_utc_ms, end_utc_ms, &input))
    }
}
