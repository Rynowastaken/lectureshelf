use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;

use chrono::NaiveDateTime;
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::schedule::{append_manual_row, manual_row, CurrentClassMatch, ManualClassChange, UnifiedSchedule};

const MAX_SEGMENT_BYTES: usize = 120;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct RecordingRecord {
    pub id: String,
    pub file_path: String,
    pub course_name: String,
    pub teacher: String,
    pub room: String,
    pub slot: String,
    pub started_at: i64,
    pub duration_ms: i64,
    pub status: String,
    pub notes: String,
    pub tags: Vec<String>,
}

pub struct Storage {
    conn: Mutex<Connection>,
    schedule_cache: Mutex<Option<Option<UnifiedSchedule>>>,
    data_version: AtomicU64,
    recordings_dir: PathBuf,
}

impl Storage {
    pub fn open(db_path: &Path, recordings_dir: PathBuf) -> Result<Self, String> {
        if let Some(parent) = db_path.parent() {
            std::fs::create_dir_all(parent)
                .map_err(|e| format!("Failed to create db dir: {e}"))?;
        }
        let conn = Connection::open(db_path)
            .map_err(|e| format!("Failed to open sqlite db: {e}"))?;
        let _ = conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA synchronous = NORMAL;
             PRAGMA busy_timeout = 5000;",
        );
        Self::from_conn(conn, recordings_dir)
    }

    #[cfg(test)]
    pub(crate) fn open_in_memory() -> Result<Self, String> {
        Self::open_in_memory_with_dir(std::env::temp_dir().join("class_recorder_test_recordings"))
    }

    #[cfg(test)]
    pub(crate) fn open_in_memory_with_dir(recordings_dir: PathBuf) -> Result<Self, String> {
        let conn = Connection::open_in_memory()
            .map_err(|e| format!("Failed to open in-memory sqlite db: {e}"))?;
        Self::from_conn(conn, recordings_dir)
    }

    fn from_conn(conn: Connection, recordings_dir: PathBuf) -> Result<Self, String> {
        conn.execute_batch(
            "
            CREATE TABLE IF NOT EXISTS schedules (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                source_url TEXT NOT NULL,
                json_data TEXT NOT NULL,
                synced_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS recordings (
                id TEXT PRIMARY KEY,
                file_path TEXT NOT NULL,
                course_name TEXT NOT NULL,
                teacher TEXT NOT NULL DEFAULT '',
                room TEXT NOT NULL DEFAULT '',
                slot TEXT NOT NULL DEFAULT '',
                started_at INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'recording',
                notes TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '[]'
            );
            CREATE INDEX IF NOT EXISTS idx_recordings_started_at
                ON recordings(started_at DESC);
            CREATE INDEX IF NOT EXISTS idx_recordings_course_started
                ON recordings(course_name, started_at DESC);
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
            ",
        )
        .map_err(|e| format!("Failed to initialize sqlite schema: {e}"))?;

        Ok(Self {
            conn: Mutex::new(conn),
            schedule_cache: Mutex::new(None),
            data_version: AtomicU64::new(1),
            recordings_dir,
        })
    }

    pub fn recordings_dir(&self) -> &Path {
        &self.recordings_dir
    }

    pub fn data_version(&self) -> u64 {
        self.data_version.load(Ordering::Acquire)
    }

    fn bump_version(&self) {
        self.data_version.fetch_add(1, Ordering::Release);
    }

    fn read_schedule_locked(conn: &Connection) -> Result<Option<UnifiedSchedule>, String> {
        let raw: Option<String> = conn.query_row("SELECT json_data FROM schedules WHERE id = 1", [], |row| row.get(0))
            .optional().map_err(|e| format!("Failed to load schedule: {e}"))?;
        raw.map(|raw| serde_json::from_str::<UnifiedSchedule>(&raw)
            .map_err(|e| format!("Failed to parse stored schedule: {e}"))).transpose()
    }

    fn write_schedule_locked(&self, conn: &Connection, schedule: &UnifiedSchedule) -> Result<(), String> {
        let json_data = serde_json::to_string(schedule)
            .map_err(|e| format!("Failed to serialize schedule: {e}"))?;
        conn.execute(
            "INSERT INTO schedules (id, source_url, json_data, synced_at)
             VALUES (1, ?1, ?2, ?3)
             ON CONFLICT(id) DO UPDATE SET
               source_url = excluded.source_url,
               json_data = excluded.json_data,
               synced_at = excluded.synced_at",
            params![schedule.source_url, json_data, schedule.synced_at],
        ).map_err(|e| format!("Failed to save schedule: {e}"))?;
        if let Ok(mut cache) = self.schedule_cache.lock() {
            *cache = Some(Some(schedule.clone()));
        }
        self.bump_version();
        Ok(())
    }

    /// A validated remote/file import replaces the entire timetable atomically.
    pub fn save_schedule(&self, schedule: &UnifiedSchedule) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        let mut replacement = schedule.clone();
        replacement.slots.retain(|row| !row.manual);
        self.write_schedule_locked(&conn, &replacement)
    }

    /// Clear only the timetable. Recording files and their metadata remain intact.
    pub fn clear_schedule(&self) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        conn.execute("DELETE FROM schedules WHERE id = 1", [])
            .map_err(|e| format!("Failed to clear timetable: {e}"))?;
        if let Ok(mut cache) = self.schedule_cache.lock() {
            *cache = Some(None);
        }
        self.bump_version();
        Ok(())
    }

    /// Apply one local edit against the latest persisted schedule under the same DB lock as sync.
    pub fn change_manual_class(&self, change: &ManualClassChange) -> Result<UnifiedSchedule, String> {
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        let mut schedule = Self::read_schedule_locked(&conn)?.unwrap_or_else(|| UnifiedSchedule {
            school_name: "My timetable".into(), source_url: String::new(), synced_at: 0, slots: vec![],
        });
        let slot = if let Some(id) = change.slot.as_deref() {
            let index = schedule.slots.iter().position(|row| row.manual && row.slot == id)
                .ok_or("The manual class is no longer available")?;
            schedule.slots.remove(index);
            id.to_owned()
        } else {
            if change.delete { return Err("Choose a manual class first".into()); }
            format!("manual-{}", uuid::Uuid::new_v4())
        };
        if !change.delete {
            append_manual_row(&mut schedule.slots, manual_row(change, slot)?)?;
        }
        self.write_schedule_locked(&conn, &schedule)?;
        Ok(schedule)
    }

    /// Replace the entire timetable with a reviewed screenshot import atomically.
    /// Validate the full new batch before writing; recordings are never touched.
    pub fn replace_manual_classes(&self, changes: &[ManualClassChange]) -> Result<UnifiedSchedule, String> {
        if changes.is_empty() || changes.len() > 128 {
            return Err("Choose between 1 and 128 reviewed classes".into());
        }
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        let mut schedule = UnifiedSchedule {
            school_name: "My timetable".into(), source_url: String::new(), synced_at: 0, slots: vec![],
        };
        for change in changes {
            if change.delete || change.slot.is_some() {
                return Err("A screenshot import can only add new classes".into());
            }
            let slot = format!("manual-{}", uuid::Uuid::new_v4());
            append_manual_row(&mut schedule.slots, manual_row(change, slot)?)?;
        }
        self.write_schedule_locked(&conn, &schedule)?;
        Ok(schedule)
    }

    pub fn load_schedule(&self) -> Result<Option<UnifiedSchedule>, String> {
        if let Ok(cache) = self.schedule_cache.lock() {
            if let Some(ref cached) = *cache {
                return Ok(cached.clone());
            }
        }
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        let parsed = Self::read_schedule_locked(&conn)?;
        if let Ok(mut cache) = self.schedule_cache.lock() {
            *cache = Some(parsed.clone());
        }
        Ok(parsed)
    }

    pub fn insert_recording(&self, rec: &RecordingRecord) -> Result<RecordingRecord, String> {
        let mut rec = rec.clone();
        let tags_json = serde_json::to_string(&rec.tags).unwrap_or_else(|_| "[]".to_string());
        {
            let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
            // Recording and Combine can prepare on different threads before either
            // writer creates its file. Reserve a name under the same DB lock as insertion.
            let requested = PathBuf::from(&rec.file_path);
            let mut candidate = requested.clone();
            let mut suffix = 1_u64;
            loop {
                let key = candidate.to_string_lossy();
                let used: bool = conn.query_row(
                    "SELECT EXISTS(SELECT 1 FROM recordings WHERE file_path = ?1)",
                    [key.as_ref()], |r| r.get(0),
                ).map_err(|e| format!("Failed to reserve recording path: {e}"))?;
                if !used && !candidate.exists() {
                    rec.file_path = key.into_owned();
                    break;
                }
                suffix += 1;
                let stem = requested.file_stem().unwrap_or_default().to_string_lossy();
                candidate = requested.with_file_name(format!("{stem}-{suffix}.m4a"));
            }
            conn.execute(
                "INSERT INTO recordings (id, file_path, course_name, teacher, room, slot, started_at, duration_ms, status, notes, tags)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)",
                params![
                    rec.id,
                    rec.file_path,
                    rec.course_name,
                    rec.teacher,
                    rec.room,
                    rec.slot,
                    rec.started_at,
                    rec.duration_ms,
                    rec.status,
                    rec.notes,
                    tags_json
                ],
            )
            .map_err(|e| format!("Failed to insert recording: {e}"))?;
        }
        self.bump_version();
        Ok(rec)
    }

    /// The course selector changes the grouping of the current take, never its open file.
    /// Conditional update also rejects commands arriving after completion or discard.
    pub fn assign_active_recording_course(
        &self,
        id: &str,
        course: Option<(&str, &str, &str, &str)>,
    ) -> Result<(), String> {
        let (name, teacher, room, slot) = course.unwrap_or(("Uncategorized", "", "", ""));
        if name.trim().is_empty() {
            return Err("Choose a named class or No class".into());
        }
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        let count = conn.execute(
            "UPDATE recordings SET course_name = ?1, teacher = ?2, room = ?3, slot = ?4
             WHERE id = ?5 AND status = 'recording'",
            params![name, teacher, room, slot, id],
        ).map_err(|e| format!("Cannot assign recording class: {e}"))?;
        if count != 1 {
            return Err("This recording is no longer active".into());
        }
        self.bump_version();
        Ok(())
    }

    pub fn complete_recording(&self, id: &str, duration_ms: i64) -> Result<RecordingRecord, String> {
        {
            let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
            let changed = conn
                .execute(
                    "UPDATE recordings SET status = 'completed', duration_ms = ?1 WHERE id = ?2",
                    params![duration_ms, id],
                )
                .map_err(|e| format!("Failed to complete recording: {e}"))?;
            if changed == 0 {
                return Err(format!("Recording not found: {id}"));
            }
        }
        self.bump_version();
        self.get_recording(id)?
            .ok_or_else(|| format!("Recording not found after update: {id}"))
    }

    pub fn get_recording(&self, id: &str) -> Result<Option<RecordingRecord>, String> {
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        conn.query_row(
            "SELECT id, file_path, course_name, teacher, room, slot, started_at, duration_ms, status, notes, tags
             FROM recordings WHERE id = ?1",
            params![id],
            row_to_recording,
        )
        .optional()
        .map_err(|e| format!("Failed to query recording: {e}"))
    }

    pub fn list_recordings(
        &self,
        course_filter: Option<&str>,
        limit: usize,
    ) -> Result<Vec<RecordingRecord>, String> {
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        let limit_i64 = limit.clamp(1, 500) as i64;
        if let Some(course) = course_filter.map(str::trim).filter(|s| !s.is_empty()) {
            let mut stmt = conn
                .prepare_cached(
                    "SELECT id, file_path, course_name, teacher, room, slot, started_at, duration_ms, status, notes, tags
                     FROM recordings WHERE course_name = ?1 ORDER BY started_at DESC LIMIT ?2",
                )
                .map_err(|e| format!("Failed to prepare query: {e}"))?;
            collect_recording_rows(stmt.query_map(params![course, limit_i64], row_to_recording))
        } else {
            let mut stmt = conn
                .prepare_cached(
                    "SELECT id, file_path, course_name, teacher, room, slot, started_at, duration_ms, status, notes, tags
                     FROM recordings ORDER BY started_at DESC LIMIT ?1",
                )
                .map_err(|e| format!("Failed to prepare query: {e}"))?;
            collect_recording_rows(stmt.query_map(params![limit_i64], row_to_recording))
        }
    }

    pub fn update_recording_notes(
        &self,
        id: &str,
        notes: Option<&str>,
        tags: Option<Vec<String>>,
    ) -> Result<RecordingRecord, String> {
        let updated = {
            let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
            let mut existing = conn
                .query_row(
                    "SELECT id, file_path, course_name, teacher, room, slot, started_at, duration_ms, status, notes, tags
                     FROM recordings WHERE id = ?1",
                    params![id],
                    row_to_recording,
                )
                .optional()
                .map_err(|e| format!("Failed to query recording: {e}"))?
                .ok_or_else(|| format!("Recording not found: {id}"))?;
            if let Some(n) = notes {
                existing.notes = n.to_string();
            }
            if let Some(t) = tags {
                existing.tags = t;
            }
            let tags_json =
                serde_json::to_string(&existing.tags).unwrap_or_else(|_| "[]".to_string());
            conn.execute(
                "UPDATE recordings SET notes = ?1, tags = ?2 WHERE id = ?3",
                params![existing.notes, tags_json, id],
            )
            .map_err(|e| format!("Failed to update notes: {e}"))?;
            existing
        };
        self.bump_version();
        Ok(updated)
    }

    /// Marks are ordinary timestamped note lines. Serialize their edits with all other
    /// database writes and change only notes, never tags or recording status.
    pub fn capture_mark(&self, id: &str, stamp: &str, caption: &str) -> Result<(), String> {
        if !stamp.starts_with('[') || !stamp.ends_with(']') || stamp.contains(['\r', '\n']) {
            return Err("Invalid mark timestamp".into());
        }
        let caption = caption.trim();
        if caption.contains(['\r', '\n']) {
            return Err("Mark caption must fit on one line".into());
        }
        {
            let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
            let mut notes: String = conn
                .query_row(
                    "SELECT notes FROM recordings WHERE id = ?1",
                    params![id],
                    |row| row.get(0),
                )
                .optional()
                .map_err(|e| format!("Failed to read marks: {e}"))?
                .ok_or_else(|| format!("Recording not found: {id}"))?;
            // Locate a whole, uncaptioned marker. Preserve arbitrary neighboring text,
            // including a concurrently added note, Unicode and CRLF line endings.
            let mut start = 0usize;
            let blank = notes.split_inclusive('\n').find_map(|line| {
                let stripped = line.trim_end_matches(['\n', '\r']);
                let found = (stripped == stamp).then_some(start + stripped.len());
                start += line.len();
                found
            });
            match (caption.is_empty(), blank) {
                (true, Some(_)) => return Ok(()), // same moment twice while paused
                (true, None) => {
                    if !notes.is_empty() && !notes.ends_with('\n') {
                        notes.push('\n');
                    }
                    notes.push_str(stamp);
                }
                (false, Some(end)) => notes.insert_str(end, &format!(" {caption}")),
                (false, None) => return Err("Mark changed; edit it in lecture notes.".into()),
            }
            conn.execute(
                "UPDATE recordings SET notes = ?1 WHERE id = ?2",
                params![notes, id],
            )
            .map_err(|e| format!("Failed to save mark: {e}"))?;
        }
        self.bump_version();
        Ok(())
    }

    pub fn delete_recording(&self, id: &str) -> Result<(), String> {
        let file_path = {
            let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
            let path: Option<String> = conn
                .query_row(
                    "SELECT file_path FROM recordings WHERE id = ?1",
                    params![id],
                    |row| row.get(0),
                )
                .optional()
                .map_err(|e| format!("Failed to query recording: {e}"))?;
            conn.execute("DELETE FROM recordings WHERE id = ?1", params![id])
                .map_err(|e| format!("Failed to delete recording: {e}"))?;
            path
        };
        self.bump_version();
        if let Some(raw_path) = file_path {
            let candidate = Path::new(&raw_path);
            let is_symlink = std::fs::symlink_metadata(candidate)
                .map(|m| m.file_type().is_symlink())
                .unwrap_or(true);
            if !is_symlink {
                if let (Ok(canon_base), Ok(canon_file)) = (
                    std::fs::canonicalize(&self.recordings_dir),
                    std::fs::canonicalize(candidate),
                ) {
                    if canon_file.starts_with(&canon_base) && canon_file != canon_base {
                        let _ = std::fs::remove_file(&canon_file);
                    }
                }
            }
        }
        Ok(())
    }

    pub fn get_setting(&self, key: &str) -> Result<Option<String>, String> {
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        conn.query_row(
            "SELECT value FROM settings WHERE key = ?1",
            params![key],
            |row| row.get(0),
        )
        .optional()
        .map_err(|e| format!("Failed to get setting: {e}"))
    }

    pub fn set_setting(&self, key: &str, value: &str) -> Result<(), String> {
        {
            let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
            conn.execute(
                "INSERT INTO settings (key, value) VALUES (?1, ?2)
                 ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                params![key, value],
            )
            .map_err(|e| format!("Failed to set setting: {e}"))?;
        }
        self.bump_version();
        Ok(())
    }

    pub fn count_course_recordings(&self, course_name: &str) -> Result<usize, String> {
        let conn = self.conn.lock().map_err(|_| "Storage lock poisoned")?;
        let count: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM recordings WHERE course_name = ?1",
                params![course_name],
                |row| row.get(0),
            )
            .map_err(|e| format!("Failed to count recordings: {e}"))?;
        Ok(count.max(0) as usize)
    }
}

fn collect_recording_rows(
    rows: rusqlite::Result<
        rusqlite::MappedRows<'_, impl FnMut(&rusqlite::Row<'_>) -> rusqlite::Result<RecordingRecord>>,
    >,
) -> Result<Vec<RecordingRecord>, String> {
    let mapped = rows.map_err(|e| format!("Failed to list recordings: {e}"))?;
    mapped
        .map(|r| r.map_err(|e| format!("Row read error: {e}")))
        .collect()
}

fn row_to_recording(row: &rusqlite::Row<'_>) -> rusqlite::Result<RecordingRecord> {
    let tags_raw: String = row.get(10)?;
    let tags: Vec<String> = serde_json::from_str(&tags_raw).unwrap_or_default();
    Ok(RecordingRecord {
        id: row.get(0)?,
        file_path: row.get(1)?,
        course_name: row.get(2)?,
        teacher: row.get(3)?,
        room: row.get(4)?,
        slot: row.get(5)?,
        started_at: row.get(6)?,
        duration_ms: row.get(7)?,
        status: row.get(8)?,
        notes: row.get(9)?,
        tags,
    })
}

/// Replaces filesystem-unsafe characters so course/room names cannot break paths or traverse dirs.
pub fn sanitize_segment(s: &str) -> String {
    safe_segments(std::iter::once(s.trim()))
}

// Sanitize and bound the result while streaming variable values, before allocating the stem.
fn safe_segments<'a>(pieces: impl IntoIterator<Item = &'a str>) -> String {
    let mut out = String::with_capacity(MAX_SEGMENT_BYTES);
    'parts: for piece in pieces {
        for ch in piece.chars() {
            let ch = match ch {
                '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|' => '_',
                _ if ch.is_control() => '_',
                _ => ch,
            };
            if out.is_empty() && (ch == '.' || ch.is_whitespace()) { continue; }
            if out.len() + ch.len_utf8() > MAX_SEGMENT_BYTES { break 'parts; }
            out.push(ch);
        }
    }
    let name = out.trim_end_matches(|c: char| c == '.' || c.is_whitespace());
    if name.is_empty() { "Uncategorized".into() } else { name.into() }
}

// Only expand tokens in the pattern, never brace-like text from the timetable itself.
fn render_stem<'a>(mut pattern: &'a str, fields: &'a [(&str, &'a str)]) -> String {
    safe_segments(std::iter::from_fn(move || {
        if pattern.is_empty() { return None; }
        if pattern.starts_with('{') {
            if let Some((key, value)) = fields.iter().find(|(key, _)| pattern.starts_with(*key)) {
                pattern = &pattern[key.len()..];
                return Some(*value);
            }
        }
        let first = pattern.chars().next().unwrap().len_utf8();
        let split = pattern[first..].find('{').map(|n| n + first).unwrap_or(pattern.len());
        let (literal, rest) = pattern.split_at(split);
        pattern = rest;
        Some(literal)
    }))
}

#[cfg(test)]
pub fn build_recording_path(
    base_dir: &Path,
    course: Option<&CurrentClassMatch>,
    dt: NaiveDateTime,
) -> PathBuf {
    build_recording_path_with_template(base_dir, course, dt, None, 1)
}

/// Formats a NaiveDateTime according to a named/pattern date format.
pub fn format_date_with_pattern(dt: NaiveDateTime, date_format: Option<&str>) -> String {
    match date_format.map(str::trim).unwrap_or("yyyy-MM-dd") {
        "yyyyMMdd" => dt.format("%Y%m%d").to_string(),
        "MM-dd" => dt.format("%m-%d").to_string(),
        "dd-MM-yyyy" => dt.format("%d-%m-%Y").to_string(),
        "yyyy.MM.dd" => dt.format("%Y.%m.%d").to_string(),
        "MM.dd" => dt.format("%m.%d").to_string(),
        "MMM dd" => dt.format("%b %d").to_string(),
        "yyyy-MM-dd EEE" => dt.format("%Y-%m-%d %a").to_string(),
        _ => dt.format("%Y-%m-%d").to_string(),
    }
}

#[cfg(test)]
pub fn build_recording_path_with_template(
    base_dir: &Path,
    course: Option<&CurrentClassMatch>,
    dt: NaiveDateTime,
    template: Option<&str>,
    lesson_number: usize,
) -> PathBuf {
    build_recording_path_with_options(base_dir, course, dt, template, None, lesson_number)
}

pub fn build_recording_path_with_options(
    base_dir: &Path,
    course: Option<&CurrentClassMatch>,
    dt: NaiveDateTime,
    template: Option<&str>,
    date_format: Option<&str>,
    lesson_number: usize,
) -> PathBuf {
    let date_str = format_date_with_pattern(dt, date_format);
    let time_str = dt.format("%H%M").to_string();
    let year_str = dt.format("%Y").to_string();
    let month_str = dt.format("%m").to_string();
    let day_str = dt.format("%d").to_string();
    let weekday_str = dt.format("%a").to_string();

    let (folder, class_name, room, teacher, slot) = match course {
        Some(m) if !m.course.name.trim().is_empty() => (
            sanitize_segment(&m.course.name),
            m.course.name.trim().to_string(),
            m.course.room.trim().to_string(),
            m.course.teacher.trim().to_string(),
            m.slot.trim().to_string(),
        ),
        _ => (
            "Uncategorized".to_string(),
            "Uncategorized".to_string(),
            String::new(),
            String::new(),
            String::new(),
        ),
    };

    let custom = template.map(str::trim).filter(|s| !s.is_empty());
    let stem = if let Some(tmpl) = custom {
        let lesson_str = lesson_number.max(1).to_string();
        let cleaned = render_stem(tmpl, &[
            ("{class}", &class_name), ("{course}", &class_name), ("{date}", &date_str),
            ("{year}", &year_str), ("{month}", &month_str), ("{day}", &day_str),
            ("{weekday}", &weekday_str), ("{time}", &time_str), ("{room}", &room),
            ("{teacher}", &teacher), ("{slot}", &slot), ("{lesson number}", &lesson_str),
            ("{lesson_number}", &lesson_str), ("{lesson}", &lesson_str),
            ("{lession number}", &lesson_str), ("{lession_number}", &lesson_str), ("{lession}", &lesson_str),
        ]);
        if cleaned.is_empty() || (cleaned == "Uncategorized" && class_name != "Uncategorized") {
            format!("{date_str}_{time_str}_{folder}")
        } else {
            cleaned
        }
    } else if class_name != "Uncategorized" {
        let room_seg = sanitize_segment(&room);
        if room.is_empty() {
            format!("{date_str}_{time_str}_{folder}")
        } else {
            format!("{date_str}_{time_str}_{folder}_{room_seg}")
        }
    } else {
        format!("{date_str}_{time_str}_Recording")
    };

    let dir = base_dir.join(folder);
    // Users can type the extension in a custom pattern; append it exactly once.
    let stem = stem.get(stem.len().saturating_sub(4)..).filter(|end| end.eq_ignore_ascii_case(".m4a"))
        .map(|_| &stem[..stem.len() - 4]).unwrap_or(&stem);
    let candidate = dir.join(format!("{stem}.m4a"));
    if !candidate.exists() {
        return candidate;
    }
    for suffix in 2u32..=9999 {
        let next = dir.join(format!("{stem}-{suffix}.m4a"));
        if !next.exists() {
            return next;
        }
    }
    dir.join(format!("{stem}-{}.m4a", uuid::Uuid::new_v4()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::schedule::{CourseSlot, MatchKind, TimeSlotRow};
    use chrono::NaiveDate;

    #[test]
    fn test_sanitize_segment_traversal_and_truncation() {
        assert_eq!(sanitize_segment(". .. ."), "Uncategorized");
        assert_eq!(sanitize_segment(".."), "Uncategorized");
        assert_eq!(sanitize_segment(" . "), "Uncategorized");
        let long_cjk = "課".repeat(60); // 180 bytes
        let sanitized = sanitize_segment(&long_cjk);
        assert!(sanitized.len() <= MAX_SEGMENT_BYTES);
        assert!(std::str::from_utf8(sanitized.as_bytes()).is_ok());
    }

    #[test]
    fn test_sanitize_and_build_path() {
        let dt = NaiveDate::from_ymd_opt(2026, 11, 13)
            .unwrap()
            .and_hms_opt(8, 10, 0)
            .unwrap();
        let m = CurrentClassMatch {
            kind: MatchKind::Active,
            slot: "1".to_string(),
            time: "08:10~09:00".to_string(),
            weekday_index: 4,
            course: CourseSlot {
                name: "C++/Web: Lab".to_string(),
                teacher: "Prof. Lin".to_string(),
                room: "10/01".to_string(),
                color: "#00DAC3".to_string(),
            },
        };
        let p = build_recording_path(Path::new("/recordings"), Some(&m), dt);
        assert_eq!(
            p,
            PathBuf::from("/recordings/C++_Web_ Lab/2026-11-13_0810_C++_Web_ Lab_10_01.m4a")
        );

        let p_none = build_recording_path(Path::new("/recordings"), None, dt);
        assert_eq!(
            p_none,
            PathBuf::from("/recordings/Uncategorized/2026-11-13_0810_Recording.m4a")
        );
    }

    #[test]
    fn test_custom_filename_template() {
        let dt = NaiveDate::from_ymd_opt(2026, 11, 13)
            .unwrap()
            .and_hms_opt(19, 30, 0)
            .unwrap();
        let m = CurrentClassMatch {
            kind: MatchKind::Active,
            slot: "3".to_string(),
            time: "10:10~11:00".to_string(),
            weekday_index: 4,
            course: CourseSlot {
                name: "Demo Course".to_string(),
                teacher: "Prof. Lin".to_string(),
                room: "Room 101".to_string(),
                color: "#00DAC3".to_string(),
            },
        };
        let p = build_recording_path_with_template(
            Path::new("/recordings"),
            Some(&m),
            dt,
            Some("{class} {date} - {lession number}"),
            3,
        );
        assert_eq!(
            p,
            PathBuf::from("/recordings/Demo Course/Demo Course 2026-11-13 - 3.m4a")
        );

        let p_fmt = build_recording_path_with_options(
            Path::new("/recordings"),
            Some(&m),
            dt,
            Some("{class} {date} - {lesson number}"),
            Some("MMM dd"),
            2,
        );
        assert_eq!(
            p_fmt,
            PathBuf::from("/recordings/Demo Course/Demo Course Nov 13 - 2.m4a")
        );
    }

    #[test]
    fn test_simultaneous_capture_and_combine_reserve_distinct_output_paths() {
        // Both callers can prepare before MediaRecorder/MediaMuxer creates either file.
        let folder = std::env::temp_dir().join(format!("recording-reserve-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&folder).unwrap();
        let storage = std::sync::Arc::new(Storage::open_in_memory_with_dir(folder.clone()).unwrap());
        let gate = std::sync::Arc::new(std::sync::Barrier::new(2));
        let workers: Vec<_> = (0..2).map(|i| {
            let (storage, gate, path) = (storage.clone(), gate.clone(), folder.join("lecture.m4a"));
            std::thread::spawn(move || {
                let rec = RecordingRecord { id: format!("rec-{i}"), file_path: path.to_string_lossy().into_owned(),
                    course_name: "Synthetic".into(), teacher: String::new(), room: String::new(),
                    slot: String::new(), started_at: 0, duration_ms: 0, status: "recording".into(),
                    notes: String::new(), tags: vec![] };
                gate.wait();
                storage.insert_recording(&rec).unwrap();
                storage.get_recording(&rec.id).unwrap().unwrap()
            })
        }).collect();
        let rows: Vec<_> = workers.into_iter().map(|w| w.join().unwrap()).collect();
        assert_ne!(rows[0].file_path, rows[1].file_path);
        std::fs::write(&rows[0].file_path, b"first").unwrap();
        std::fs::write(&rows[1].file_path, b"second").unwrap();
        storage.delete_recording(&rows[0].id).unwrap();
        assert_eq!(std::fs::read(&rows[1].file_path).unwrap(), b"second");
        std::fs::remove_dir_all(folder).unwrap();
    }

    #[test]
    fn filename_preserves_literal_course_tokens_and_adds_one_extension() {
        let dt = NaiveDate::from_ymd_opt(2026, 11, 18).unwrap().and_hms_opt(10, 15, 0).unwrap();
        let course = CurrentClassMatch { kind: MatchKind::Active, slot: "3".into(), time: "10:00~11:00".into(),
            weekday_index: 2, course: CourseSlot { name: "Media {room}".into(), teacher: "Tutor".into(), room: "Studio".into(), color: "".into() } };
        let p = build_recording_path_with_options(Path::new("/recordings"), Some(&course), dt,
            Some("{year}-{month}-{day}-{weekday}_{class}_{room}.M4A"), None, 1);
        assert_eq!(p.file_name().unwrap().to_str().unwrap(), "2026-11-18-Wed_Media {room}_Studio.m4a");
    }

    #[test]
    fn filename_bounds_unicode_and_preserves_unknown_tokens() {
        assert_eq!(render_stem("文{class}/{unknown}", &[("{class}", "門")]), "文門_{unknown}");
        assert_eq!(render_stem("{class}XX", &[("{class}", &"課".repeat(100))]), "課".repeat(40));
    }

    #[test]
    fn test_sqlite_recording_lifecycle_and_notes() {
        let storage = Storage::open_in_memory().unwrap();
        let v0 = storage.data_version();
        let rec = RecordingRecord {
            id: "rec-1".to_string(),
            file_path: "/tmp/nonexistent.m4a".to_string(),
            course_name: "Demo Course".to_string(),
            teacher: "Prof. Lin".to_string(),
            room: "Room 101".to_string(),
            slot: "1".to_string(),
            started_at: 1700000000,
            duration_ms: 0,
            status: "recording".to_string(),
            notes: String::new(),
            tags: vec![],
        };
        storage.insert_recording(&rec).unwrap();
        assert!(storage.data_version() > v0);
        let completed = storage.complete_recording("rec-1", 12000).unwrap();
        assert_eq!(completed.status, "completed");
        assert_eq!(completed.duration_ms, 12000);

        let updated = storage
            .update_recording_notes(
                "rec-1",
                Some("Discussed midterm project"),
                Some(vec!["midterm".to_string(), "summary".to_string()]),
            )
            .unwrap();
        assert_eq!(updated.notes, "Discussed midterm project");
        assert_eq!(updated.tags, vec!["midterm", "summary"]);

        storage.capture_mark("rec-1", "[00:02]", "").unwrap();
        storage.capture_mark("rec-1", "[00:02]", "").unwrap();
        storage.capture_mark("rec-1", "[00:05]", "").unwrap();
        storage.capture_mark("rec-1", "[00:02]", "例題").unwrap();
        assert!(storage
            .capture_mark("rec-1", "[00:02]", "stale edit")
            .is_err());
        assert!(storage.capture_mark("unknown", "[00:01]", "").is_err());
        let marked = storage.get_recording("rec-1").unwrap().unwrap();
        assert_eq!(
            marked.notes,
            "Discussed midterm project\n[00:02] 例題\n[00:05]"
        );
        assert_eq!(marked.tags, vec!["midterm", "summary"]);
        assert_eq!(marked.duration_ms, 12000);
        let list = storage.list_recordings(Some("Demo Course"), 10).unwrap();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].id, "rec-1");
    }

    #[test]
    fn live_class_assignment_changes_only_course_metadata_and_can_be_cleared() {
        let db = Storage::open_in_memory().unwrap();
        let rec = db.insert_recording(&RecordingRecord {
            id: "active".into(), file_path: "/synthetic/original.m4a".into(),
            course_name: "Uncategorized".into(), teacher: "".into(), room: "".into(), slot: "".into(),
            started_at: 42, duration_ms: 123, status: "recording".into(),
            notes: "[00:02] 例題".into(), tags: vec!["review".into()],
        }).unwrap();
        let before = db.data_version();
        db.assign_active_recording_course(&rec.id, Some(("會計學", "王老師", "205", "3"))).unwrap();
        let assigned = RecordingRecord {
            course_name: "會計學".into(), teacher: "王老師".into(), room: "205".into(), slot: "3".into(),
            ..rec.clone()
        };
        assert_eq!(db.list_recordings(Some("會計學"), 10).unwrap(), vec![assigned]);
        assert!(db.list_recordings(Some("Uncategorized"), 10).unwrap().is_empty());
        assert!(db.data_version() > before);
        db.assign_active_recording_course(&rec.id, None).unwrap();
        assert_eq!(db.get_recording(&rec.id).unwrap(), Some(rec));
    }

    #[test]
    fn stale_or_invalid_class_assignment_cannot_modify_either_take() {
        let db = Storage::open_in_memory().unwrap();
        let a = db.insert_recording(&RecordingRecord {
            id: "A".into(), file_path: "/synthetic/a.m4a".into(), course_name: "A class".into(),
            teacher: "".into(), room: "".into(), slot: "".into(), started_at: 1, duration_ms: 0,
            status: "recording".into(), notes: "note A".into(), tags: vec![],
        }).unwrap();
        let finished_a = db.complete_recording(&a.id, 5000).unwrap();
        let b = db.insert_recording(&RecordingRecord {
            id: "B".into(), file_path: "/synthetic/b.m4a".into(), ..a
        }).unwrap();
        let version = db.data_version();
        assert!(db.assign_active_recording_course("A", Some(("Wrong", "", "", ""))).is_err());
        assert!(db.assign_active_recording_course("removed", None).is_err());
        assert!(db.assign_active_recording_course("B", Some(("  ", "", "", ""))).is_err());
        assert_eq!(db.data_version(), version);
        assert_eq!(db.get_recording("A").unwrap(), Some(finished_a));
        assert_eq!(db.get_recording("B").unwrap(), Some(b));
    }

    #[test]
    fn test_sqlite_schedule_roundtrip() {
        let storage = Storage::open_in_memory().unwrap();
        let sched = UnifiedSchedule {
            school_name: "國立臺中科技大學".to_string(),
            source_url: "https://kewutong.cloud-service.win/api/v2/share/EXAMPLE01".to_string(),
            synced_at: 1700000000,
            slots: vec![TimeSlotRow {
                slot: "1".to_string(),
                time: "08:10~09:00".to_string(),
                days: vec![None, None, None, None, None, None, None],
                manual: false,
            }],
        };
        storage.save_schedule(&sched).unwrap();
        let loaded = storage.load_schedule().unwrap().unwrap();
        assert_eq!(loaded, sched);
    }

    fn manual_change(name: &str, day: usize, start: &str, end: &str) -> ManualClassChange {
        ManualClassChange {
            slot: None, delete: false, weekday_index: Some(day),
            start: Some(start.into()), end: Some(end.into()), name: Some(name.into()),
            teacher: Some("Tutor".into()), room: Some("Room 42".into()),
        }
    }

    #[test]
    fn manual_create_edit_and_remove_updates_current_class_without_relabelling_recordings() {
        let db = Storage::open_in_memory().unwrap();
        let change = manual_change("Design", 0, "09:00", "10:00");
        let saved = db.change_manual_class(&change).unwrap();
        assert_eq!(saved.school_name, "My timetable");
        assert_eq!(saved.source_url, "");
        assert_eq!(saved.slots.len(), 1);
        let slot = saved.slots[0].slot.clone();
        let now = chrono::NaiveDate::from_ymd_opt(2026, 12, 28).unwrap().and_hms_opt(9, 30, 0).unwrap();
        let matched = crate::schedule::match_current_class(&saved, now, 15).unwrap();
        assert_eq!(matched.course.name, "Design");
        assert_eq!(matched.course.room, "Room 42");
        assert_eq!(matched.slot, slot);

        // The same stable identity follows the class even when its time/day changes.
        let mut moved = manual_change("Design", 1, "09:30", "10:30");
        moved.slot = Some(slot.clone());
        let saved = db.change_manual_class(&moved).unwrap();
        assert_eq!(saved.slots.len(), 1);
        assert_eq!(saved.slots[0].slot, slot);
        assert!(crate::schedule::match_current_class(&saved, now, 15).is_none());
        assert_eq!(crate::schedule::match_current_class(&saved, now + chrono::Duration::days(1), 15).unwrap().slot, slot);
        moved.delete = true;
        assert!(db.change_manual_class(&moved).unwrap().slots.is_empty());
        assert!(db.change_manual_class(&moved).is_err());
        // Removing the last local course remains a valid, reloadable empty timetable.
        assert!(db.load_schedule().unwrap().unwrap().slots.is_empty());
    }

    #[test]
    fn manual_overlap_validation_and_import_replacement_are_atomic() {
        let db = Storage::open_in_memory().unwrap();
        let imported = crate::schedule::parse_schedule_json(
            r#"{"schoolName":"School","slots":[{"slot":"1","time":"08:00~09:00","days":[{"name":"Imported","room":"Lab"}],"manual":true}]}"#,
            "https://school.example/schedule"
        ).unwrap();
        assert!(!imported.slots[0].manual);
        db.save_schedule(&imported).unwrap();
        assert!(db.change_manual_class(&manual_change("Overlap", 0, "08:45", "09:30")).is_err());
        assert_eq!(db.load_schedule().unwrap().unwrap(), imported);
        assert!(db.change_manual_class(&manual_change("Invalid", 8, "09:00", "10:00")).is_err());
        assert!(db.change_manual_class(&manual_change("Invalid", 0, "10:00", "09:00")).is_err());
        assert!(db.change_manual_class(&manual_change("Invalid", 0, "24:00", "25:00")).is_err());
        assert!(db.change_manual_class(&manual_change(" ", 0, "09:00", "10:00")).is_err());

        let saved = db.change_manual_class(&manual_change("Adjacent", 0, "09:00", "10:00")).unwrap();
        assert_eq!(saved.slots.len(), 2);
        assert_eq!(saved.source_url, imported.source_url);
        let saved = db.change_manual_class(&manual_change("Different weekday", 1, "08:30", "09:30")).unwrap();
        assert_eq!(saved.slots.len(), 3);
        // A local request cannot edit a provider-owned class.
        let mut remove = manual_change("Ignored", 0, "08:00", "09:00");
        remove.slot = Some("1".into()); remove.delete = true;
        assert!(db.change_manual_class(&remove).is_err());
        assert_eq!(db.load_schedule().unwrap().unwrap(), saved);
        // Import replaces every earlier class, including conflicting manual entries.
        let conflicting = crate::schedule::parse_schedule_json(
            r#"{"slots":[{"slot":"replacement","time":"09:15~10:15","days":[{"name":"New provider course"}]}]}"#,
            "https://school.example/replaced"
        ).unwrap();
        db.save_schedule(&conflicting).unwrap();
        assert_eq!(db.load_schedule().unwrap().unwrap(), conflicting);
    }

    #[test]
    fn clearing_schedule_preserves_recordings_and_allows_fresh_import() {
        let db = Storage::open_in_memory().unwrap();
        let previous = crate::schedule::parse_schedule_json(
            r#"{"slots":[{"slot":"1","time":"08:10～09:00","days":[null,{"name":"PE"}]}]}"#,
            "https://school.example/old").unwrap();
        db.save_schedule(&previous).unwrap();
        db.change_manual_class(&manual_change("Manual", 1, "09:00", "10:00")).unwrap();
        assert_eq!(db.load_schedule().unwrap().unwrap().slots.len(), 2);
        let recording = RecordingRecord {
            id: "keep".into(), file_path: "/tmp/keep.m4a".into(), course_name: "PE".into(),
            teacher: "Teacher".into(), room: "Gym".into(), slot: "1".into(), started_at: 1700000000,
            duration_ms: 12000, status: "completed".into(), notes: "Keep my notes".into(), tags: vec!["tag".into()],
        };
        db.insert_recording(&recording).unwrap();
        let version = db.data_version();
        db.clear_schedule().unwrap();
        assert!(db.load_schedule().unwrap().is_none());
        assert!(db.data_version() > version);
        db.clear_schedule().unwrap();
        let replacement = crate::schedule::parse_schedule_json(
            r#"{"slots":[{"slot":"2","time":"09:00~10:00","days":[null,{"name":"Programming"}]}]}"#,
            "https://school.example/new").unwrap();
        db.save_schedule(&replacement).unwrap();
        assert_eq!(db.load_schedule().unwrap().unwrap(), replacement);
        assert_eq!(db.get_recording("keep").unwrap(), Some(recording));
    }

    #[test]
    fn screenshot_batch_replaces_old_classes_only_after_validation() {
        let db = Storage::open_in_memory().unwrap();
        let imported = crate::schedule::parse_schedule_json(
            r#"{"schoolName":"School","slots":[{"slot":"1","time":"08:00~09:00","days":[{"name":"Provider"}]}]}"#,
            "https://school.example/schedule"
        ).unwrap();
        db.save_schedule(&imported).unwrap();
        let initial = db.change_manual_class(&manual_change("Existing manual", 1, "09:00", "10:00")).unwrap();
        let good = manual_change("Reviewed Chinese 課程", 0, "10:00", "11:00");
        // The first valid candidate must not be saved when a later row overlaps.
        let collision = manual_change("Conflict", 0, "10:30", "11:30");
        assert!(db.replace_manual_classes(&[good, collision]).is_err());
        assert_eq!(db.load_schedule().unwrap().unwrap(), initial);
        let good = manual_change("Reviewed Chinese 課程", 0, "10:00", "11:00");
        let next = manual_change("English", 2, "08:00", "09:00");
        let saved = db.replace_manual_classes(&[good, next]).unwrap();
        assert!(saved.source_url.is_empty());
        assert_eq!(saved.slots.len(), 2);
        assert!(saved.slots.iter().all(|row| row.manual));
        for initial_row in &initial.slots { assert!(!saved.slots.contains(initial_row)); }
        let mut illegal = manual_change("Attempted edit", 1, "10:00", "11:00");
        illegal.slot = Some("1".into());
        assert!(db.replace_manual_classes(&[illegal]).is_err());
        assert!(db.replace_manual_classes(&[]).is_err());
        assert_eq!(db.load_schedule().unwrap().unwrap(), saved);
    }

    #[test]
    fn manual_classes_survive_reopening_the_database() {
        let dir = std::env::temp_dir().join(format!("lectureshelf-manual-test-{}", uuid::Uuid::new_v4()));
        let db_path = dir.join("test.sqlite");
        let saved = {
            let db = Storage::open(&db_path, dir.join("recordings")).unwrap();
            db.change_manual_class(&manual_change("Persistent", 5, "07:00", "08:00")).unwrap()
        };
        {
            let db = Storage::open(&db_path, dir.join("recordings")).unwrap();
            assert_eq!(db.load_schedule().unwrap(), Some(saved));
        }
        // This uniquely created test directory contains no user's schedule or recordings.
        std::fs::remove_dir_all(&dir).unwrap();
    }

}
