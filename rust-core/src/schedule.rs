use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::sync::OnceLock;
use std::time::Duration;

use chrono::{Datelike, NaiveDateTime, NaiveTime, Weekday};
use reqwest::header::ACCEPT;
use reqwest::{redirect, StatusCode, Url};
use serde::{Deserialize, Serialize};

const EPORTAL_SCHEDULE_PATH: &str = "/api/class-schedule";
const MAX_SCHEDULE_BODY_BYTES: usize = 2 * 1024 * 1024;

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
struct KewutongResponse {
    #[allow(dead_code)]
    #[serde(default)]
    status: String,
    #[serde(default)]
    school_name: String,
    #[serde(default)]
    data: Vec<RawSlotRow>,
}

#[derive(Debug, Deserialize)]
struct EportalWrappedResponse {
    #[serde(default, alias = "schoolName", alias = "school_name")]
    school_name: String,
    #[serde(default)]
    slots: Vec<RawSlotRow>,
}

#[derive(Debug, Deserialize)]
struct AisScheduleResponse {
    periods: Vec<RawSlotRow>,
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
            "Invalid or missing share code in uni-campus-app URL".to_string(),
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
            return Err("Schedule URL host is not allowed (private or loopback address)".to_string());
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

fn parse_raw_rows(rows: Vec<RawSlotRow>) -> Vec<TimeSlotRow> {
    rows.into_iter()
        .map(|row| {
            let slot_str = match row.slot {
                serde_json::Value::String(s) => s,
                serde_json::Value::Number(n) => n.to_string(),
                other => other.to_string(),
            };
            let mut days = Vec::with_capacity(7);
            for d in row.days.into_iter().take(7) {
                let parsed = if d.is_object() {
                    let name = d
                        .get("name")
                        .or_else(|| d.get("courseName"))
                        .and_then(|v| v.as_str())
                        .map(str::trim)
                        .unwrap_or("");
                    if name.is_empty() {
                        None
                    } else {
                        Some(CourseSlot {
                            name: name.to_string(),
                            teacher: d
                                .get("teacher")
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .trim()
                                .to_string(),
                            room: d
                                .get("room")
                                .or_else(|| d.get("location"))
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .trim()
                                .to_string(),
                            color: d
                                .get("color")
                                .and_then(|v| v.as_str())
                                .unwrap_or("#6750A4")
                                .trim()
                                .to_string(),
                        })
                    }
                } else {
                    None
                };
                days.push(parsed);
            }
            while days.len() < 7 {
                days.push(None);
            }
            TimeSlotRow {
                slot: slot_str,
                time: row.time.trim().to_string(),
                days,
            }
        })
        .collect()
}

/// Parses either kewutong/uni-campus-app JSON or Personal-NUTC-Eportal JSON into UnifiedSchedule.
pub fn parse_schedule_json(raw: &str, source_url: &str) -> Result<UnifiedSchedule, String> {
    let raw = raw.trim_start_matches('\u{feff}');
    let now = chrono::Utc::now().timestamp();

    if let Ok(ais) = serde_json::from_str::<AisScheduleResponse>(raw) {
        if ais.stale {
            return Err("NUTC ePortal could only return a stale timetable. Refresh it in the portal and try again.".into());
        }
        if ais.periods.is_empty()
            || ais
                .periods
                .iter()
                .any(|row| row.days.len() != 7 || parse_time_range(&row.time).is_none())
        {
            return Err("NUTC ePortal returned invalid timetable periods".into());
        }
        return Ok(UnifiedSchedule {
            school_name: "國立臺中科技大學".into(),
            source_url: source_url.into(),
            synced_at: now,
            slots: parse_raw_rows(ais.periods),
        });
    }

    if let Ok(ep) = serde_json::from_str::<EportalWrappedResponse>(raw) {
        if !ep.slots.is_empty() {
            return Ok(UnifiedSchedule {
                school_name: if ep.school_name.is_empty() {
                    "NUTC Eportal".to_string()
                } else {
                    ep.school_name
                },
                source_url: source_url.to_string(),
                synced_at: now,
                slots: parse_raw_rows(ep.slots),
            });
        }
    }

    if let Ok(kw) = serde_json::from_str::<KewutongResponse>(raw) {
        if !kw.data.is_empty() {
            return Ok(UnifiedSchedule {
                school_name: if kw.school_name.is_empty() {
                    "國立臺中科技大學".to_string()
                } else {
                    kw.school_name
                },
                source_url: source_url.to_string(),
                synced_at: now,
                slots: parse_raw_rows(kw.data),
            });
        }
    }

    if let Ok(rows) = serde_json::from_str::<Vec<RawSlotRow>>(raw) {
        if !rows.is_empty() {
            return Ok(UnifiedSchedule {
                school_name: "NUTC Eportal".to_string(),
                source_url: source_url.to_string(),
                synced_at: now,
                slots: parse_raw_rows(rows),
            });
        }
    }

    Err("Unrecognized schedule JSON format".to_string())
}

fn parse_time_range(range: &str) -> Option<(NaiveTime, NaiveTime)> {
    let normalized = range.replace(['～', '-', '–', '—'], "~");
    let mut parts = normalized.split('~');
    let start_str = parts.next()?.trim();
    let end_str = parts.next()?.trim();
    if parts.next().is_some() {
        return None;
    }
    let start = NaiveTime::parse_from_str(start_str, "%H:%M").ok()?;
    let end = NaiveTime::parse_from_str(end_str, "%H:%M").ok()?;
    if start > end {
        return None;
    }
    Some((start, end))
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
                if now_time >= start && now_time <= end {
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

async fn fetch_schedule_at(
    client: &reqwest::Client,
    url: &Url,
) -> Result<UnifiedSchedule, String> {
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
