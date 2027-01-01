use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::sync::OnceLock;
use std::time::Duration;

use chrono::{Datelike, NaiveDateTime, NaiveTime, Weekday};
use reqwest::header::ACCEPT;
use reqwest::{redirect, StatusCode, Url};
use serde::{Deserialize, Serialize};

const EPORTAL_SCHEDULE_PATH: &str = "/api/class-schedule";
const MAX_SCHEDULE_BODY_BYTES: usize = 2 * 1024 * 1024;
const MAX_PERIODS: usize = 512;
const MAX_LABEL_BYTES: usize = 4096;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CourseSlot {
    pub name: String,
    #[serde(default)]
    pub teacher: String,
    #[serde(default)]
    pub room: String,
    #[serde(default)]
    pub color: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct TimeSlotRow {
    pub slot: String,
    pub time: String,
    /// 7 entries: Monday (0) .. Sunday (6)
    pub days: Vec<Option<CourseSlot>>,
    // Imported JSON is never trusted to set this local-only flag.
    #[serde(default)]
    pub manual: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UnifiedSchedule {
    pub school_name: String,
    pub source_url: String,
    pub synced_at: i64,
    pub slots: Vec<TimeSlotRow>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum MatchKind {
    Active,
    Upcoming,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CurrentClassMatch {
    pub kind: MatchKind,
    pub slot: String,
    pub time: String,
    pub weekday_index: usize,
    pub course: CourseSlot,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ScheduleEnvelope {
    #[serde(default, alias = "school_name")]
    school_name: String,
    periods: Option<Vec<RawSlotRow>>,
    slots: Option<Vec<RawSlotRow>>,
    data: Option<Vec<RawSlotRow>>,
    #[serde(default)]
    stale: bool,
}

#[derive(Debug, Deserialize)]
struct RawSlotRow {
    slot: serde_json::Value,
    time: String,
    #[serde(default)]
    days: Vec<serde_json::Value>,
}

fn is_valid_share_code(code: &str) -> bool {
    !code.is_empty()
        && code
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
}

fn normalize_share_url(parsed: &Url) -> Option<Result<String, String>> {
    let host = parsed.host_str()?;
    if !host.eq_ignore_ascii_case("uni-campus-app.pages.dev") {
        return None;
    }
    let rest = parsed.path().strip_prefix("/s/")?;
    let code = rest.split('/').next().unwrap_or("").trim();
    if !is_valid_share_code(code) {
        return Some(Err(
            "Invalid or missing share code in uni-campus-app URL".to_string()
        ));
    }
    Some(Ok(format!(
        "https://kewutong.cloud-service.win/api/v2/share/{code}"
    )))
}

fn is_forbidden_v4(v4: Ipv4Addr) -> bool {
    let o = v4.octets();
    v4.is_loopback()
        || v4.is_private()
        || v4.is_link_local()
        || v4.is_unspecified()
        || v4.is_broadcast()
        || v4.is_multicast()
        || o[0] == 0
        || (o[0] == 100 && (o[1] & 0b1100_0000) == 64)
}

fn is_forbidden_v6(v6: Ipv6Addr) -> bool {
    let seg0 = v6.segments()[0];
    if v6.is_loopback()
        || v6.is_unspecified()
        || v6.is_multicast()
        || (seg0 & 0xfe00) == 0xfc00
        || (seg0 & 0xffc0) == 0xfe80
    {
        return true;
    }
    if let Some(v4) = v6.to_ipv4() {
        return is_forbidden_v4(v4);
    }
    false
}

pub(crate) fn validate_remote_url(url: &Url, require_https: bool) -> Result<(), String> {
    let scheme = url.scheme();
    if require_https {
        if scheme != "https" {
            return Err("Schedule URL must use https://".to_string());
        }
    } else if scheme != "http" && scheme != "https" {
        return Err("Schedule URL must use http:// or https://".to_string());
    }

    let host_raw = url
        .host_str()
        .ok_or_else(|| "Schedule URL is missing a host".to_string())?;
    let host_unbracketed = host_raw
        .strip_prefix('[')
        .and_then(|s| s.strip_suffix(']'))
        .unwrap_or(host_raw);

    if let Ok(ip) = host_unbracketed.parse::<IpAddr>() {
        let forbidden = match ip {
            IpAddr::V4(v4) => is_forbidden_v4(v4),
            IpAddr::V6(v6) => is_forbidden_v6(v6),
        };
        if forbidden {
            return Err(
                "Schedule URL host is not allowed (private or loopback address)".to_string(),
            );
        }
        return Ok(());
    }

    let normalized_host = host_unbracketed.trim_end_matches('.').to_ascii_lowercase();
    if normalized_host.is_empty()
        || normalized_host == "localhost"
        || normalized_host.ends_with(".localhost")
        || normalized_host.ends_with(".local")
        || normalized_host.ends_with(".internal")
    {
        return Err("Schedule URL host is not allowed".to_string());
    }

    Ok(())
}

/// Resolves a user-entered schedule source (uni-campus-app share URL, raw share code,
/// or Personal-NUTC-Eportal JSON endpoint) into a fetchable JSON URL.
pub fn resolve_schedule_source_url(input: &str) -> Result<String, String> {
    let trimmed = input.trim();
    if trimmed.is_empty() {
        return Err("Schedule source URL cannot be empty".to_string());
    }

    // Direct share code like "EXAMPLE01"
    if !trimmed.contains("://") && !trimmed.contains('/') {
        if is_valid_share_code(trimmed) {
            return Ok(format!(
                "https://kewutong.cloud-service.win/api/v2/share/{trimmed}"
            ));
        }
        return Err(format!("Invalid schedule source or share code: {trimmed}"));
    }

    let parsed =
        Url::parse(trimmed).map_err(|_| format!("Unsupported schedule source URL: {trimmed}"))?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return Err(format!("Unsupported schedule source URL: {trimmed}"));
    }

    if let Some(normalized) = normalize_share_url(&parsed) {
        return normalized;
    }

    Ok(trimmed.to_string())
}

fn parse_raw_rows(rows: Vec<RawSlotRow>, exact_week: bool) -> Result<Vec<TimeSlotRow>, String> {
    if rows.is_empty() || rows.len() > MAX_PERIODS {
        return Err(format!(
            "Timetable must have between 1 and {MAX_PERIODS} periods"
        ));
    }
    rows.into_iter()
        .enumerate()
        .map(|(idx, row)| {
            // Reject the entire document before replacing the last good timetable.
            let invalid = || {
                format!(
                    "Invalid timetable period {} (check its slot, time and weekdays)",
                    idx + 1
                )
            };
            let slot = match row.slot {
                serde_json::Value::String(s) => s.trim().to_owned(),
                serde_json::Value::Number(n) if n.is_u64() || n.is_i64() => n.to_string(),
                _ => return Err(invalid()),
            };
            if slot.is_empty()
                || slot.len() > 256
                || row.time.len() > 128
                || parse_time_range(&row.time).is_none()
                || !(1..=7).contains(&row.days.len())
                || (exact_week && row.days.len() != 7)
            {
                return Err(invalid());
            }
            let mut days = Vec::with_capacity(7);
            for cell in row.days {
                let course = match cell {
                    serde_json::Value::Null => None,
                    serde_json::Value::String(ref s) if s.trim().is_empty() => None,
                    serde_json::Value::Object(ref m) if m.is_empty() => None,
                    serde_json::Value::Object(ref m) => {
                        let label = |keys: &[&str]| -> Result<Option<&str>, String> {
                            match keys.iter().find_map(|key| m.get(*key)) {
                                None | Some(serde_json::Value::Null) => Ok(None),
                                Some(serde_json::Value::String(s))
                                    if s.len() <= MAX_LABEL_BYTES =>
                                {
                                    Ok(Some(s.trim()))
                                }
                                _ => Err(invalid()),
                            }
                        };
                        let name = label(&["name", "courseName"])?.ok_or_else(&invalid)?;
                        if name.is_empty() {
                            None
                        } else {
                            Some(CourseSlot {
                                name: name.into(),
                                teacher: label(&["teacher"])?.unwrap_or("").into(),
                                room: label(&["room", "location"])?.unwrap_or("").into(),
                                color: label(&["color"])?.unwrap_or("#6750A4").into(),
                            })
                        }
                    }
                    _ => return Err(invalid()),
                };
                days.push(course);
            }
            // Legacy exports may omit empty trailing weekdays.
            days.resize(7, None);
            Ok(TimeSlotRow {
                slot,
                time: row.time.trim().into(),
                days,
                manual: false,
            })
        })
        .collect()
}

/// Parses either kewutong/uni-campus-app JSON or Personal-NUTC-Eportal JSON into UnifiedSchedule.
pub fn parse_schedule_json(raw: &str, source_url: &str) -> Result<UnifiedSchedule, String> {
    if raw.len() > MAX_SCHEDULE_BODY_BYTES {
        return Err("Timetable JSON exceeds the 2 MiB limit".into());
    }
    let raw = raw.trim_start_matches('\u{feff}').trim_start();
    let invalid = || "Unrecognized schedule JSON format".to_owned();
    let (school, rows, exact_week) = if raw.starts_with('[') {
        (
            "NUTC Eportal".into(),
            serde_json::from_str::<Vec<RawSlotRow>>(raw).map_err(|_| invalid())?,
            false,
        )
    } else {
        let doc = serde_json::from_str::<ScheduleEnvelope>(raw).map_err(|_| invalid())?;
        if let Some(periods) = doc.periods {
            if doc.stale {
                return Err("NUTC ePortal could only return a stale timetable. Refresh it in the portal and try again.".into());
            }
            ("國立臺中科技大學".into(), periods, true)
        } else if let Some(rows) = doc.slots {
            (
                if doc.school_name.is_empty() {
                    "NUTC Eportal".into()
                } else {
                    doc.school_name
                },
                rows,
                false,
            )
        } else if let Some(rows) = doc.data {
            (
                if doc.school_name.is_empty() {
                    "國立臺中科技大學".into()
                } else {
                    doc.school_name
                },
                rows,
                false,
            )
        } else {
            return Err(invalid());
        }
    };
    if school.len() > MAX_LABEL_BYTES {
        return Err("Timetable school name is too long".into());
    }
    Ok(UnifiedSchedule {
        school_name: school,
        source_url: source_url.into(),
        synced_at: chrono::Utc::now().timestamp(),
        slots: parse_raw_rows(rows, exact_week)?,
    })
}

pub(crate) fn parse_time_range(range: &str) -> Option<(NaiveTime, NaiveTime)> {
    let normalized = range.replace(['～', '-', '–', '—'], "~");
    let mut parts = normalized.split('~');
    let start_str = parts.next()?.trim();
    let end_str = parts.next()?.trim();
    if parts.next().is_some() {
        return None;
    }
    let start = NaiveTime::parse_from_str(start_str, "%H:%M").ok()?;
    let end = NaiveTime::parse_from_str(end_str, "%H:%M").ok()?;
    if start >= end {
        return None;
    }
    Some((start, end))
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ManualClassChange {
    pub slot: Option<String>,
    #[serde(default)]
    pub delete: bool,
    pub weekday_index: Option<usize>,
    pub start: Option<String>,
    pub end: Option<String>,
    pub name: Option<String>,
    pub teacher: Option<String>,
    pub room: Option<String>,
}

/// Validate using the same clock parser as recording classification, not a separate notion of time.
pub(crate) fn manual_row(change: &ManualClassChange, slot: String) -> Result<TimeSlotRow, String> {
    let day = change.weekday_index.filter(|day| *day < 7).ok_or("Choose a weekday")?;
    let start = change.start.as_deref().unwrap_or("").trim();
    let end = change.end.as_deref().unwrap_or("").trim();
    let (start, end) = parse_time_range(&format!("{start}~{end}"))
        .ok_or("Enter a valid start and end time (end must be later)")?;
    let text = |value: Option<&String>| -> Result<String, String> {
        let value = value.map(|s| s.trim()).unwrap_or("");
        if value.len() > MAX_LABEL_BYTES || value.chars().any(char::is_control) {
            return Err("Class details are too long or contain invalid characters".into());
        }
        Ok(value.into())
    };
    let name = text(change.name.as_ref())?;
    if name.is_empty() {
        return Err("Enter a course name".into());
    }
    let mut days = vec![None; 7];
    days[day] = Some(CourseSlot {
        name,
        teacher: text(change.teacher.as_ref())?,
        room: text(change.room.as_ref())?,
        color: "#6750A4".into(),
    });
    Ok(TimeSlotRow {
        slot,
        time: format!("{}~{}", start.format("%H:%M"), end.format("%H:%M")),
        days,
        manual: true,
    })
}

pub(crate) fn append_manual_row(slots: &mut Vec<TimeSlotRow>, row: TimeSlotRow) -> Result<(), String> {
    if slots.len() >= MAX_PERIODS {
        return Err("The timetable has reached its maximum number of periods".into());
    }
    let (start, end) = parse_time_range(&row.time).ok_or("Invalid manual class time")?;
    for existing in slots.iter() {
        let Some((a, b)) = parse_time_range(&existing.time) else { continue };
        if start >= b || a >= end { continue; }
        for day in 0..7 {
            let manual = row.days.get(day).and_then(Option::as_ref);
            let other = existing.days.get(day).and_then(Option::as_ref);
            if let (Some(m), Some(o)) = (manual, other) {
                return Err(format!("{} overlaps {} on {} ({}). Choose a different time or remove one of these classes.",
                    m.name, o.name, ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"][day],
                    existing.time));
            }
        }
    }
    slots.push(row);
    // Stable chronological order; other days can share the same time.
    slots.sort_by_key(|row| parse_time_range(&row.time).map(|(start, _)| start));
    Ok(())
}

fn weekday_to_index(wd: Weekday) -> usize {
    match wd {
        Weekday::Mon => 0,
        Weekday::Tue => 1,
        Weekday::Wed => 2,
        Weekday::Thu => 3,
        Weekday::Fri => 4,
        Weekday::Sat => 5,
        Weekday::Sun => 6,
    }
}

/// Finds the currently active class or an upcoming class starting within `grace_minutes`.
pub fn match_current_class(
    schedule: &UnifiedSchedule,
    local_dt: NaiveDateTime,
    grace_minutes: i64,
) -> Option<CurrentClassMatch> {
    let day_idx = weekday_to_index(local_dt.weekday());
    let now_time = local_dt.time();

    // Pass 1: exact active class
    for row in &schedule.slots {
        if let Some(Some(course)) = row.days.get(day_idx) {
            if let Some((start, end)) = parse_time_range(&row.time) {
                if now_time >= start && now_time < end {
                    return Some(CurrentClassMatch {
                        kind: MatchKind::Active,
                        slot: row.slot.clone(),
                        time: row.time.clone(),
                        weekday_index: day_idx,
                        course: course.clone(),
                    });
                }
            }
        }
    }

    // Pass 2: upcoming class within grace_minutes (compared in seconds to avoid 59s truncation)
    let grace_secs = grace_minutes.max(0).saturating_mul(60);
    let mut best_upcoming: Option<(i64, CurrentClassMatch)> = None;
    for row in &schedule.slots {
        if let Some(Some(course)) = row.days.get(day_idx) {
            if let Some((start, _end)) = parse_time_range(&row.time) {
                let diff_secs = (start - now_time).num_seconds();
                if diff_secs > 0 && diff_secs <= grace_secs {
                    let candidate = CurrentClassMatch {
                        kind: MatchKind::Upcoming,
                        slot: row.slot.clone(),
                        time: row.time.clone(),
                        weekday_index: day_idx,
                        course: course.clone(),
                    };
                    match &best_upcoming {
                        Some((best_diff, _)) if diff_secs >= *best_diff => {}
                        _ => best_upcoming = Some((diff_secs, candidate)),
                    }
                }
            }
        }
    }

    best_upcoming.map(|(_, m)| m)
}

fn schedule_http_client() -> &'static reqwest::Client {
    static HTTP_CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    HTTP_CLIENT.get_or_init(|| {
        let policy = redirect::Policy::custom(|attempt| {
            if attempt.previous().len() >= 5 {
                attempt.stop()
            } else if validate_remote_url(attempt.url(), false).is_err() {
                attempt.error("Redirect to forbidden host")
            } else {
                attempt.follow()
            }
        });
        reqwest::Client::builder()
            .redirect(policy)
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

pub async fn fetch_schedule(source_input: &str) -> Result<UnifiedSchedule, String> {
    let resolved = resolve_schedule_source_url(source_input)?;
    let url = Url::parse(&resolved).map_err(|_| "Invalid schedule source URL".to_string())?;
    validate_remote_url(&url, false)?;
    fetch_schedule_inner(schedule_http_client(), &url).await
}

async fn fetch_schedule_inner(
    client: &reqwest::Client,
    url: &Url,
) -> Result<UnifiedSchedule, String> {
    let result = fetch_schedule_at(client, url).await;

    // A root URL may already serve schedule JSON. If it does not, try the Portal API.
    if result.is_err() && url.path() == "/" {
        let endpoint = url
            .join(EPORTAL_SCHEDULE_PATH)
            .map_err(|e| format!("Failed to construct portal schedule URL: {e}"))?;
        return fetch_schedule_at(client, &endpoint).await;
    }
    result
}

async fn fetch_schedule_at(client: &reqwest::Client, url: &Url) -> Result<UnifiedSchedule, String> {
    let is_eportal = url.path() == EPORTAL_SCHEDULE_PATH;
    let mut resp = client
        .get(url.clone())
        .header(ACCEPT, "application/json")
        // A cold portal request may open a browser and sign in to AIS on the server.
        .timeout(Duration::from_secs(if is_eportal { 120 } else { 15 }))
        .send()
        .await
        .map_err(|e| format!("Failed to fetch schedule: {}", e.without_url()))?;
    let status = resp.status();
    let requires_sign_in =
        is_eportal && matches!(status, StatusCode::UNAUTHORIZED | StatusCode::FORBIDDEN);
    if !status.is_success() && !requires_sign_in {
        return Err(format!("Schedule server returned HTTP {status}"));
    }

    if let Some(len) = resp.content_length() {
        if len > MAX_SCHEDULE_BODY_BYTES as u64 {
            return Err("Schedule response exceeds 2 MiB limit".into());
        }
    }

    let mut raw_bytes = Vec::new();
    while let Some(chunk) = resp
        .chunk()
        .await
        .map_err(|e| format!("Failed to read schedule response: {}", e.without_url()))?
    {
        if raw_bytes.len().saturating_add(chunk.len()) > MAX_SCHEDULE_BODY_BYTES {
            return Err("Schedule response exceeds 2 MiB limit".into());
        }
        raw_bytes.extend_from_slice(&chunk);
    }
    let body = String::from_utf8(raw_bytes)
        .map_err(|_| "Schedule response is not valid UTF-8".to_string())?;

    if requires_sign_in {
        if serde_json::from_str::<serde_json::Value>(&body).is_ok_and(|error| {
            error.get("code").and_then(|code| code.as_str()) == Some("EPORTAL_LOGIN_REQUIRED")
        }) {
            return Err("Sign in to ePortal on the NUTC Portal dashboard, then sync again.".into());
        }
        return Err("This NUTC Portal requires browser access. Open it to sign in, then import its timetable JSON.".into());
    }
    if is_eportal && body.trim_start().starts_with('<') {
        return Err("NUTC Portal returned a web page. If it requires browser access, sign in there and import its timetable JSON.".into());
    }

    parse_schedule_json(&body, url.as_str())
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::{http::StatusCode, routing::get, Router};
    use chrono::NaiveDate;

    // Shaped like Personal-NUTC-Eportal's /api/class-schedule response.
    const AIS_SCHEDULE: &str = r#"{
        "source":"NUTC AIS", "sourceUrl":"https://ais.example.edu/student/courses/my_week_time.aspx",
        "timezone":"Asia/Taipei", "fetchedAt":"2026-11-17T12:00:00.000Z", "termLabel":"115年(上)",
        "dayLabels":["週一","週二","週三","週四","週五","週六","週日"],
        "periods":[{"slot":"11","time":"19:10~20:00","days":[{},{"name":"Algorithms","teacher":"Prof. Wang","room":"Room 201"},{},{},{},{},{"name":"PE","teacher":"Prof. Chen","room":"Gym"}]}],
        "courses":[], "scheduledCells":2, "cached":false, "stale":false, "calendar":{"days":[]}
    }"#;

    #[tokio::test]
    async fn fetches_the_ais_schedule_from_a_dashboard_url_and_keeps_its_endpoint() {
        let app = Router::new()
            .route("/", get(|| async { "<html>NUTC Portal</html>" }))
            .route("/api/class-schedule", get(|| async { AIS_SCHEDULE }));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let origin = format!("http://{}", listener.local_addr().unwrap());
        let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });

        let url = Url::parse(&origin).unwrap();
        let parsed = fetch_schedule_inner(&reqwest::Client::new(), &url)
            .await
            .unwrap();
        assert_eq!(parsed.source_url, format!("{origin}/api/class-schedule"));
        assert_eq!(parsed.school_name, "國立臺中科技大學");
        let row = &parsed.slots[0];
        assert_eq!(row.slot, "11");
        assert_eq!(row.time, "19:10~20:00");
        assert!(row.days[0].is_none());
        assert_eq!(row.days[6].as_ref().unwrap().name, "PE");

        let tuesday = NaiveDate::from_ymd_opt(2026, 11, 17)
            .unwrap()
            .and_hms_opt(19, 30, 0)
            .unwrap();
        let matched = match_current_class(&parsed, tuesday, 15).unwrap();
        assert_eq!(matched.kind, MatchKind::Active);
        assert_eq!(matched.course.name, "Algorithms");
        assert_eq!(matched.course.teacher, "Prof. Wang");
        assert_eq!(matched.course.room, "Room 201");
        server.abort();
    }

    #[tokio::test]
    async fn a_protected_portal_endpoint_explains_how_to_import() {
        let app = Router::new().route(
            "/api/class-schedule",
            get(|| async { (StatusCode::FORBIDDEN, "Authentication required") }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = format!(
            "http://{}/api/class-schedule",
            listener.local_addr().unwrap()
        );
        let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });

        let url = Url::parse(&endpoint).unwrap();
        let error = fetch_schedule_inner(&reqwest::Client::new(), &url)
            .await
            .unwrap_err();
        assert!(error.contains("sign in"), "{error}");
        assert!(error.contains("JSON"), "{error}");
        server.abort();
    }

    #[tokio::test]
    async fn rejects_loopback_and_private_schedule_urls() {
        assert!(fetch_schedule("http://127.0.0.1:8080/api/class-schedule")
            .await
            .is_err());
        assert!(fetch_schedule("http://localhost:8080/api/class-schedule")
            .await
            .is_err());
        assert!(fetch_schedule("http://169.254.169.254/latest/meta-data/")
            .await
            .is_err());
        assert!(fetch_schedule("http://10.0.0.1/schedule").await.is_err());
        assert!(fetch_schedule("http://[::1]:8080/schedule").await.is_err());
    }

    #[test]
    fn imports_ais_json_without_using_the_private_ais_url_for_refresh() {
        let parsed = parse_schedule_json(AIS_SCHEDULE, "").unwrap();
        assert_eq!(parsed.source_url, "");
        assert_eq!(parsed.slots[0].days[1].as_ref().unwrap().name, "Algorithms");
    }

    #[test]
    fn rejects_an_incomplete_or_stale_ais_timetable() {
        assert!(parse_schedule_json(r#"{"periods":[]}"#, "").is_err());
        assert!(parse_schedule_json(
            r#"{"periods":[{"slot":"1","time":"08:10~09:00","days":[{}]}]}"#,
            ""
        )
        .is_err());
        assert!(parse_schedule_json(
            &AIS_SCHEDULE.replace("\"stale\":false", "\"stale\":true"),
            ""
        )
        .unwrap_err()
        .contains("stale"));
    }

    #[test]
    fn test_resolve_uni_campus_share_url() {
        assert_eq!(
            resolve_schedule_source_url("https://uni-campus-app.pages.dev/s/EXAMPLE01").unwrap(),
            "https://kewutong.cloud-service.win/api/v2/share/EXAMPLE01"
        );
        assert_eq!(
            resolve_schedule_source_url("EXAMPLE01").unwrap(),
            "https://kewutong.cloud-service.win/api/v2/share/EXAMPLE01"
        );
        assert_eq!(
            resolve_schedule_source_url("https://my-eportal.example.com/api/schedule").unwrap(),
            "https://my-eportal.example.com/api/schedule"
        );
        assert!(resolve_schedule_source_url("   ").is_err());
        assert!(resolve_schedule_source_url("https://uni-campus-app.pages.dev/s/").is_err());
    }

    #[test]
    fn test_parse_kewutong_schedule() {
        let raw = r##"{
            "status":"ok",
            "nickname":"",
            "schoolName":"國立臺中科技大學",
            "expiresAt":1802314774943,
            "data":[
                {"slot":"1","time":"08:10~09:00","days":[{},{"name":"PE","teacher":"Prof. Chen","room":"Room 100","color":"#FFD600"},{"name":"Demo Course","teacher":"Prof. Lin","room":"Room 101","color":"#00DAC3"},{},{},{},{}]}
            ]
        }"##;
        let parsed = parse_schedule_json(
            raw,
            "https://kewutong.cloud-service.win/api/v2/share/EXAMPLE01",
        )
        .unwrap();
        assert_eq!(parsed.school_name, "國立臺中科技大學");
        assert_eq!(parsed.slots.len(), 1);
        assert!(parsed.slots[0].days[0].is_none());
        let tue = parsed.slots[0].days[1].as_ref().unwrap();
        assert_eq!(tue.name, "PE");
        assert_eq!(tue.teacher, "Prof. Chen");
        assert_eq!(tue.room, "Room 100");
    }

    #[test]
    fn test_parse_eportal_schedule() {
        let raw = r##"{
            "status": "ok",
            "schoolName": "NUTC Eportal",
            "slots": [
                {"slot":"5","time":"13:25~14:15","days":[{"name":"Algorithms","teacher":"Prof. Wang","room":"Room 201"},{},{},{},{},{},{}]}
            ]
        }"##;
        let parsed = parse_schedule_json(raw, "https://eportal.example.com/api/schedule").unwrap();
        assert_eq!(parsed.school_name, "NUTC Eportal");
        assert_eq!(parsed.slots[0].days[0].as_ref().unwrap().name, "Algorithms");
    }

    #[test]
    fn rejects_invalid_rows_without_overwriting_a_valid_schedule() {
        let valid = r#"{"slot":"A","time":"09:00~10:00","days":[{"name":"Design"}]}"#;
        let bad = [
            r#"{"slot":"B","time":"25:99~25:99","days":[{}]}"#,
            r#"{"slot":"B","time":"10:00~09:00","days":[{}]}"#,
            r#"{"slot":"B","time":"10:00~10:00","days":[{}]}"#,
            r#"{"slot":"B","time":"09:00~10:00"}"#,
            r#"{"slot":{},"time":"09:00~10:00","days":[{}]}"#,
            r#"{"slot":"B","time":"09:00~10:00","days":[{"name":12}]}"#,
            r#"{"slot":"B","time":"09:00~10:00","days":[{}, {}, {}, {}, {}, {}, {}, {}]}"#,
        ];
        let db = crate::storage::Storage::open_in_memory().unwrap();
        let previous = parse_schedule_json(&format!("[{valid}]"), "").unwrap();
        db.save_schedule(&previous).unwrap();
        for row in bad {
            for body in [
                format!(r#"{{"slots":[{valid},{row}]}}"#),
                format!(r#"{{"data":[{valid},{row}]}}"#),
                format!("[{valid},{row}]"),
            ] {
                assert!(
                    parse_schedule_json(&body, "")
                        .and_then(|s| db.save_schedule(&s))
                        .is_err(),
                    "accepted invalid row: {row}"
                );
                assert_eq!(db.load_schedule().unwrap().as_ref(), Some(&previous));
            }
        }
        // Legacy arrays with omitted trailing weekdays still work.
        assert_eq!(
            parse_schedule_json(&format!("[{valid}]"), "")
                .unwrap()
                .slots[0]
                .days
                .len(),
            7
        );
    }

    #[test]
    fn rejects_unreasonable_label_row_and_document_sizes() {
        let row =
            |name: &str| serde_json::json!({"slot":1,"time":"09:00~10:00","days":[{"name":name}]});
        assert!(
            parse_schedule_json(&serde_json::json!([row(&"x".repeat(8192))]).to_string(), "")
                .is_err()
        );
        assert!(
            parse_schedule_json(&serde_json::json!(vec![row("C"); 513]).to_string(), "").is_err()
        );
        let raw = format!(
            "{}{}",
            " ".repeat(MAX_SCHEDULE_BODY_BYTES),
            serde_json::json!([row("C")])
        );
        assert!(parse_schedule_json(&raw, "").is_err());
    }

    #[test]
    fn at_shared_period_boundary_new_course_wins() {
        let raw = r#"[{"slot":"A","time":"09:00~10:00","days":[{"name":"First"}]},
            {"slot":"A","time":"10:00~11:00","days":[{"name":"Second"}]}]"#;
        let schedule = parse_schedule_json(raw, "").unwrap();
        let at = NaiveDate::from_ymd_opt(2026, 12, 28)
            .unwrap()
            .and_hms_opt(10, 0, 0)
            .unwrap();
        assert_eq!(
            match_current_class(&schedule, at, 0).unwrap().course.name,
            "Second"
        );
    }

    #[test]
    fn test_parse_time_range_validation() {
        assert!(parse_time_range("08:10~09:00").is_some());
        assert!(parse_time_range("09:00~08:10").is_none());
        assert!(parse_time_range("08:10~09:00~10:00").is_none());
    }

    #[test]
    fn test_match_current_class_active_and_grace() {
        let raw = r##"{
            "status":"ok",
            "schoolName":"國立臺中科技大學",
            "data":[
                {"slot":"1","time":"08:10~09:00","days":[{},{"name":"PE","teacher":"Prof. Chen","room":"Room 100","color":"#FFD600"},{},{},{},{},{}]}
            ]
        }"##;
        let sched = parse_schedule_json(raw, "test").unwrap();

        // 2026-11-10 is Tuesday (index 1)
        let active_dt = NaiveDate::from_ymd_opt(2026, 11, 10)
            .unwrap()
            .and_hms_opt(8, 30, 0)
            .unwrap();
        let m1 = match_current_class(&sched, active_dt, 15).unwrap();
        assert_eq!(m1.kind, MatchKind::Active);
        assert_eq!(m1.course.name, "PE");

        // 30 seconds before class starts (verifies no 59-second blind spot)
        let just_before_dt = NaiveDate::from_ymd_opt(2026, 11, 10)
            .unwrap()
            .and_hms_opt(8, 9, 30)
            .unwrap();
        let m_sec = match_current_class(&sched, just_before_dt, 15).unwrap();
        assert_eq!(m_sec.kind, MatchKind::Upcoming);
        assert_eq!(m_sec.course.name, "PE");

        let upcoming_dt = NaiveDate::from_ymd_opt(2026, 11, 10)
            .unwrap()
            .and_hms_opt(7, 58, 0)
            .unwrap();
        let m2 = match_current_class(&sched, upcoming_dt, 15).unwrap();
        assert_eq!(m2.kind, MatchKind::Upcoming);
        assert_eq!(m2.course.name, "PE");

        let none_dt = NaiveDate::from_ymd_opt(2026, 11, 15)
            .unwrap()
            .and_hms_opt(23, 0, 0)
            .unwrap();
        assert!(match_current_class(&sched, none_dt, 15).is_none());
    }
}
