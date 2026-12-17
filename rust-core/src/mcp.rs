use std::convert::Infallible;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr};
use std::path::Path as FsPath;
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context, Poll};
use std::time::Duration;

use axum::body::{Body, Bytes};
use axum::extract::{DefaultBodyLimit, Path, Request, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::middleware::{self, Next};
use axum::response::sse::{Event, KeepAlive, Sse};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::Local;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::io::{AsyncRead, ReadBuf};
use tokio::sync::{mpsc, watch, Mutex, Semaphore};
use tokio::task::JoinHandle;
use tokio_stream::wrappers::ReceiverStream;

use crate::schedule::{
    fetch_schedule, match_current_class, resolve_schedule_source_url, validate_remote_url,
};
use crate::storage::{RecordingRecord, Storage};

const MIN_AUTH_TOKEN_LEN: usize = 16;
const MAX_REQUEST_BODY_BYTES: usize = 256 * 1024;
const MAX_CONCURRENT_SSE: usize = 4;
const FILE_STREAM_CHUNK_BYTES: usize = 64 * 1024;

pub trait RecordingController: Send + Sync {
    fn start_recording(&self, course_json: &str) -> Result<RecordingRecord, String>;
    fn stop_recording(&self) -> Result<RecordingRecord, String>;
}

pub struct McpState {
    pub storage: Arc<Storage>,
    pub controller: Arc<dyn RecordingController>,
    pub auth_token: String,
    pub port: u16,
    pub allow_lan: bool,
    pub request_log: Mutex<Vec<String>>,
    sse_semaphore: Arc<Semaphore>,
    shutdown_rx: watch::Receiver<bool>,
}

impl McpState {
    async fn log_call(&self, entry: String) {
        let mut log = self.request_log.lock().await;
        log.push(entry);
        if log.len() > 50 {
            let excess = log.len() - 50;
            log.drain(0..excess);
        }
    }
}

pub struct McpServerHandle {
    pub port: u16,
    shutdown_tx: Option<watch::Sender<bool>>,
    server_task: Option<JoinHandle<()>>,
}

impl McpServerHandle {
    pub async fn start(
        port: u16,
        auth_token: Option<String>,
        allow_lan: bool,
        storage: Arc<Storage>,
        controller: Arc<dyn RecordingController>,
    ) -> Result<(Self, Arc<McpState>), String> {
        let token = auth_token
            .map(|s| s.trim().to_string())
            .filter(|s| s.len() >= MIN_AUTH_TOKEN_LEN)
            .ok_or_else(|| {
                format!(
                    "MCP auth token is required and must be at least {MIN_AUTH_TOKEN_LEN} characters"
                )
            })?;

        let addr = if allow_lan {
            SocketAddr::from(([0, 0, 0, 0], port))
        } else {
            SocketAddr::from(([127, 0, 0, 1], port))
        };
        let listener = tokio::net::TcpListener::bind(addr)
            .await
            .map_err(|e| format!("Failed to bind MCP server on port {port}: {e}"))?;
        let actual_port = listener
            .local_addr()
            .map(|a| a.port())
            .unwrap_or(port);

        let (shutdown_tx, shutdown_rx) = watch::channel(false);
        let state = Arc::new(McpState {
            storage,
            controller,
            auth_token: token,
            port: actual_port,
            allow_lan,
            request_log: Mutex::new(Vec::new()),
            sse_semaphore: Arc::new(Semaphore::new(MAX_CONCURRENT_SSE)),
            shutdown_rx: shutdown_rx.clone(),
        });
        let router = build_router(state.clone());

        let mut serve_shutdown = shutdown_rx;
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, router)
                .with_graceful_shutdown(async move {
                    if !*serve_shutdown.borrow() {
                        let _ = serve_shutdown.changed().await;
                    }
                })
                .await;
        });

        Ok((
            Self {
                port: actual_port,
                shutdown_tx: Some(shutdown_tx),
                server_task: Some(server_task),
            },
            state,
        ))
    }

    pub fn stop(&mut self) {
        if let Some(tx) = self.shutdown_tx.take() {
            let _ = tx.send(true);
        }
    }

    pub async fn stop_async(&mut self) {
        self.stop();
        if let Some(mut handle) = self.server_task.take() {
            if tokio::time::timeout(Duration::from_secs(3), &mut handle)
                .await
                .is_err()
            {
                handle.abort();
                let _ = handle.await;
            }
        }
    }
}

impl Drop for McpServerHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

pub fn build_router(state: Arc<McpState>) -> Router {
    Router::new()
        .route("/health", get(health_handler))
        .route("/mcp", post(mcp_post_handler).get(mcp_sse_handler))
        .route("/files/:id", get(file_download_handler))
        .layer(DefaultBodyLimit::max(MAX_REQUEST_BODY_BYTES))
        .layer(middleware::from_fn_with_state(
            state.clone(),
            validate_origin_and_host,
        ))
        .with_state(state)
}

fn is_allowed_host(host: &str, expected_port: u16, allow_lan: bool) -> bool {
    if host.is_empty() {
        return false;
    }
    if let Some(rest) = host.strip_prefix('[') {
        let Some((ipv6_str, after)) = rest.split_once(']') else {
            return false;
        };
        let port = if after.is_empty() {
            None
        } else if let Some(port_str) = after.strip_prefix(':') {
            let Ok(p) = port_str.parse::<u16>() else {
                return false;
            };
            Some(p)
        } else {
            return false;
        };
        let Ok(ip) = ipv6_str.parse::<Ipv6Addr>() else {
            return false;
        };
        if ip.is_loopback() {
            return port.is_none() || port == Some(expected_port);
        }
        return allow_lan && port == Some(expected_port);
    }

    let (hostname, port) = match host.split_once(':') {
        Some((h, p_str)) => {
            if p_str.contains(':') {
                return false;
            }
            let Ok(p) = p_str.parse::<u16>() else {
                return false;
            };
            (h, Some(p))
        }
        None => (host, None),
    };

    if hostname.eq_ignore_ascii_case("localhost") || hostname == "127.0.0.1" {
        return port.is_none() || port == Some(expected_port);
    }

    if allow_lan && hostname.parse::<Ipv4Addr>().is_ok() {
        return port == Some(expected_port);
    }

    false
}

async fn validate_origin_and_host(
    State(state): State<Arc<McpState>>,
    req: Request,
    next: Next,
) -> Response {
    if req.headers().contains_key(header::ORIGIN) {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({"error": "Forbidden: Origin header is not allowed"})),
        )
            .into_response();
    }

    if let Some(host_val) = req.headers().get(header::HOST) {
        let Ok(host_str) = host_val.to_str() else {
            return (
                StatusCode::FORBIDDEN,
                Json(json!({"error": "Forbidden: invalid Host header"})),
            )
                .into_response();
        };
        if !is_allowed_host(host_str.trim(), state.port, state.allow_lan) {
            return (
                StatusCode::FORBIDDEN,
                Json(json!({"error": "Forbidden: Host header not allowed"})),
            )
                .into_response();
        }
    }

    next.run(req).await
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    let max_len = a.len().max(b.len());
    let mut diff: u8 = if a.len() == b.len() { 0 } else { 1 };
    for i in 0..max_len {
        let x = a.get(i).copied().unwrap_or(0);
        let y = b.get(i).copied().unwrap_or(0);
        diff |= x ^ y;
    }
    diff == 0
}

fn check_auth(headers: &HeaderMap, expected: &str) -> Result<(), Response> {
    if expected.len() < MIN_AUTH_TOKEN_LEN {
        return Err((
            StatusCode::UNAUTHORIZED,
            Json(json!({"error": "Unauthorized"})),
        )
            .into_response());
    }
    let provided = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| {
            let trimmed = v.trim();
            let prefix = trimmed.get(..7)?;
            if prefix.eq_ignore_ascii_case("bearer ") {
                Some(trimmed[7..].trim())
            } else {
                None
            }
        });
    match provided {
        Some(tok) if constant_time_eq(tok.as_bytes(), expected.as_bytes()) => Ok(()),
        _ => Err((
            StatusCode::UNAUTHORIZED,
            Json(json!({"error": "Unauthorized: invalid or missing Bearer token"})),
        )
            .into_response()),
    }
}

async fn health_handler() -> Json<Value> {
    Json(json!({ "status": "ok" }))
}

async fn mcp_sse_handler(
    headers: HeaderMap,
    State(state): State<Arc<McpState>>,
) -> Result<Sse<ReceiverStream<Result<Event, Infallible>>>, Response> {
    check_auth(&headers, &state.auth_token)?;
    let permit = state
        .sse_semaphore
        .clone()
        .try_acquire_owned()
        .map_err(|_| {
            (
                StatusCode::TOO_MANY_REQUESTS,
                Json(json!({"error": "Too many concurrent SSE connections"})),
            )
                .into_response()
        })?;

    let (tx, rx) = mpsc::channel::<Result<Event, Infallible>>(4);
    let mut shutdown_rx = state.shutdown_rx.clone();
    tokio::spawn(async move {
        let _permit = permit;
        let mut interval = tokio::time::interval(Duration::from_secs(15));
        loop {
            if *shutdown_rx.borrow() {
                break;
            }
            tokio::select! {
                _ = interval.tick() => {
                    let event = Event::default()
                        .event("ping")
                        .data(r#"{"status":"alive"}"#);
                    if tx.send(Ok(event)).await.is_err() {
                        break;
                    }
                }
                changed = shutdown_rx.changed() => {
                    if changed.is_err() || *shutdown_rx.borrow() {
                        break;
                    }
                }
                _ = tx.closed() => {
                    break;
                }
            }
        }
    });

    Ok(Sse::new(ReceiverStream::new(rx)).keep_alive(KeepAlive::default()))
}

struct FileStream {
    file: tokio::fs::File,
    buf: Vec<u8>,
}

impl tokio_stream::Stream for FileStream {
    type Item = Result<Bytes, std::io::Error>;

    fn poll_next(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Option<Self::Item>> {
        let this = self.as_mut().get_mut();
        let mut read_buf = ReadBuf::new(&mut this.buf);
        match Pin::new(&mut this.file).poll_read(cx, &mut read_buf) {
            Poll::Pending => Poll::Pending,
            Poll::Ready(Err(e)) => Poll::Ready(Some(Err(e))),
            Poll::Ready(Ok(())) => {
                let filled = read_buf.filled();
                if filled.is_empty() {
                    Poll::Ready(None)
                } else {
                    Poll::Ready(Some(Ok(Bytes::copy_from_slice(filled))))
                }
            }
        }
    }
}

fn sanitize_download_id(id: &str) -> String {
    let cleaned: String = id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '_' || *c == '-')
        .take(128)
        .collect();
    if cleaned.is_empty() {
        "recording".to_string()
    } else {
        cleaned
    }
}

async fn file_download_handler(
    headers: HeaderMap,
    Path(id): Path<String>,
    State(state): State<Arc<McpState>>,
) -> Result<Response, Response> {
    check_auth(&headers, &state.auth_token)?;

    let storage = state.storage.clone();
    let rec_id = id.clone();
    let rec = tokio::task::spawn_blocking(move || storage.get_recording(&rec_id))
        .await
        .map_err(|_| (StatusCode::INTERNAL_SERVER_ERROR, "Internal server error").into_response())?
        .map_err(|_| (StatusCode::INTERNAL_SERVER_ERROR, "Internal server error").into_response())?
        .ok_or_else(|| (StatusCode::NOT_FOUND, "Recording not found").into_response())?;

    let recordings_dir = state.storage.recordings_dir().to_path_buf();
    let raw_file_path = rec.file_path.clone();
    let verified_path = tokio::task::spawn_blocking(move || {
        let candidate = FsPath::new(&raw_file_path);
        let is_symlink = std::fs::symlink_metadata(candidate)
            .map(|m| m.file_type().is_symlink())
            .unwrap_or(true);
        if is_symlink {
            return Err(());
        }
        let canon_base = std::fs::canonicalize(&recordings_dir).map_err(|_| ())?;
        let canon_file = std::fs::canonicalize(candidate).map_err(|_| ())?;
        if canon_file.starts_with(&canon_base) && canon_file != canon_base {
            Ok(canon_file)
        } else {
            Err(())
        }
    })
    .await
    .map_err(|_| (StatusCode::INTERNAL_SERVER_ERROR, "Internal server error").into_response())?
    .map_err(|_| (StatusCode::NOT_FOUND, "Audio file not found").into_response())?;

    let file = tokio::fs::File::open(&verified_path)
        .await
        .map_err(|_| (StatusCode::NOT_FOUND, "Audio file not found").into_response())?;
    let content_length = file.metadata().await.ok().map(|m| m.len());

    let safe_id = sanitize_download_id(&rec.id);
    let stream = FileStream {
        file,
        buf: vec![0u8; FILE_STREAM_CHUNK_BYTES],
    };

    let mut builder = Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, "audio/mp4")
        .header(
            header::CONTENT_DISPOSITION,
            format!("inline; filename=\"{safe_id}.m4a\""),
        );
    if let Some(len) = content_length {
        builder = builder.header(header::CONTENT_LENGTH, len.to_string());
    }
    builder
        .body(Body::from_stream(stream))
        .map_err(|_| (StatusCode::INTERNAL_SERVER_ERROR, "Internal server error").into_response())
}

#[derive(Debug, Deserialize)]
struct JsonRpcRequest {
    jsonrpc: Option<String>,
    id: Option<Value>,
    method: String,
    #[serde(default)]
    params: Value,
}

#[derive(Debug, Serialize)]
struct JsonRpcResponse {
    jsonrpc: &'static str,
    id: Value,
    #[serde(skip_serializing_if = "Option::is_none")]
    result: Option<Value>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<Value>,
}

fn ok_resp(id: Value, result: Value) -> Json<JsonRpcResponse> {
    Json(JsonRpcResponse {
        jsonrpc: "2.0",
        id,
        result: Some(result),
        error: None,
    })
}

fn err_resp(id: Value, code: i32, message: impl Into<String>) -> Json<JsonRpcResponse> {
    Json(JsonRpcResponse {
        jsonrpc: "2.0",
        id,
        result: None,
        error: Some(json!({ "code": code, "message": message.into() })),
    })
}

fn tool_ok(payload: Value) -> Value {
    let text = serde_json::to_string_pretty(&payload).unwrap_or_else(|_| payload.to_string());
    json!({
        "content": [{ "type": "text", "text": text }],
        "structuredContent": payload,
        "isError": false
    })
}

fn tool_err(message: impl Into<String>) -> Value {
    json!({
        "content": [{ "type": "text", "text": message.into() }],
        "isError": true
    })
}

fn sanitize_log_method(method: &str) -> String {
    method
        .chars()
        .filter(|c| !c.is_control())
        .take(64)
        .collect()
}

async fn mcp_post_handler(
    headers: HeaderMap,
    State(state): State<Arc<McpState>>,
    body: Bytes,
) -> Result<Response, Response> {
    check_auth(&headers, &state.auth_token)?;

    let req: JsonRpcRequest = match serde_json::from_slice(&body) {
        Ok(r) => r,
        Err(_) => {
            return Ok(err_resp(Value::Null, -32700, "Parse error: invalid JSON").into_response());
        }
    };

    if req.jsonrpc.as_deref() != Some("2.0") {
        let id = req.id.unwrap_or(Value::Null);
        return Ok(
            err_resp(id, -32600, "Invalid Request: jsonrpc must be \"2.0\"").into_response(),
        );
    }

    let safe_method = sanitize_log_method(&req.method);
    state
        .log_call(format!("{} {}", Local::now().format("%H:%M:%S"), safe_method))
        .await;

    if req.id.is_none() || req.method.starts_with("notifications/") {
        return Ok(StatusCode::ACCEPTED.into_response());
    }
    let id = req.id.unwrap_or(Value::Null);

    let resp = match req.method.as_str() {
        "initialize" => ok_resp(
            id,
            json!({
                "protocolVersion": "2024-11-05",
                "capabilities": {
                    "tools": { "listChanged": false },
                    "resources": { "subscribe": false, "listChanged": false }
                },
                "serverInfo": {
                    "name": "lecture-shelf-mcp",
                    "version": env!("CARGO_PKG_VERSION")
                }
            }),
        ),
        "ping" => ok_resp(id, json!({})),
        "tools/list" => ok_resp(id, json!({ "tools": tool_definitions() })),
        "tools/call" => {
            let name = req
                .params
                .get("name")
                .and_then(|v| v.as_str())
                .unwrap_or("");
            let args = req
                .params
                .get("arguments")
                .cloned()
                .unwrap_or_else(|| json!({}));
            let res = dispatch_tool(&state, name, args).await;
            ok_resp(id, res)
        }
        "resources/list" => ok_resp(
            id,
            json!({
                "resources": [
                    {
                        "uri": "schedule://weekly",
                        "name": "Weekly Class Schedule",
                        "mimeType": "application/json"
                    },
                    {
                        "uri": "recordings://index",
                        "name": "Class Recordings Index",
                        "mimeType": "application/json"
                    }
                ]
            }),
        ),
        "resources/read" => {
            let uri = req
                .params
                .get("uri")
                .and_then(|v| v.as_str())
                .unwrap_or("");
            match uri {
                "schedule://weekly" => {
                    let storage = state.storage.clone();
                    match tokio::task::spawn_blocking(move || storage.load_schedule()).await {
                        Ok(Ok(sched)) => ok_resp(
                            id,
                            json!({
                                "contents": [{
                                    "uri": uri,
                                    "mimeType": "application/json",
                                    "text": serde_json::to_string_pretty(&sched).unwrap_or_default()
                                }]
                            }),
                        ),
                        Ok(Err(e)) => err_resp(id, -32000, e),
                        Err(e) => err_resp(id, -32000, format!("Task join error: {e}")),
                    }
                }
                "recordings://index" => {
                    let storage = state.storage.clone();
                    match tokio::task::spawn_blocking(move || storage.list_recordings(None, 200))
                        .await
                    {
                        Ok(Ok(recs)) => ok_resp(
                            id,
                            json!({
                                "contents": [{
                                    "uri": uri,
                                    "mimeType": "application/json",
                                    "text": serde_json::to_string_pretty(&recs).unwrap_or_default()
                                }]
                            }),
                        ),
                        Ok(Err(e)) => err_resp(id, -32000, e),
                        Err(e) => err_resp(id, -32000, format!("Task join error: {e}")),
                    }
                }
                _ => err_resp(id, -32602, format!("Unknown resource URI: {uri}")),
            }
        }
        other => err_resp(id, -32601, format!("Method not found: {other}")),
    };

    Ok(resp.into_response())
}

async fn dispatch_tool(state: &Arc<McpState>, name: &str, args: Value) -> Value {
    match name {
        "get_schedule" => {
            let storage = state.storage.clone();
            match tokio::task::spawn_blocking(move || storage.load_schedule()).await {
                Ok(Ok(Some(sched))) => tool_ok(serde_json::to_value(sched).unwrap_or(Value::Null)),
                Ok(Ok(None)) => tool_err("No schedule synced yet. Call sync_schedule first."),
                Ok(Err(e)) => tool_err(e),
                Err(e) => tool_err(format!("Task join error: {e}")),
            }
        }
        "get_current_class" => {
            let storage = state.storage.clone();
            match tokio::task::spawn_blocking(move || storage.load_schedule()).await {
                Ok(Ok(Some(sched))) => {
                    let now = Local::now().naive_local();
                    let matched = match_current_class(&sched, now, 15);
                    tool_ok(json!({ "currentClass": matched }))
                }
                Ok(Ok(None)) => tool_ok(json!({ "currentClass": null })),
                Ok(Err(e)) => tool_err(e),
                Err(e) => tool_err(format!("Task join error: {e}")),
            }
        }
        "list_recordings" => {
            let course = args
                .get("course_name")
                .and_then(|v| v.as_str())
                .map(str::to_string);
            let limit = args
                .get("limit")
                .and_then(|v| v.as_u64())
                .map(|v| v.clamp(1, 200) as usize)
                .unwrap_or(50);
            let storage = state.storage.clone();
            match tokio::task::spawn_blocking(move || {
                storage.list_recordings(course.as_deref(), limit)
            })
            .await
            {
                Ok(Ok(recs)) => tool_ok(json!({ "recordings": recs })),
                Ok(Err(e)) => tool_err(e),
                Err(e) => tool_err(format!("Task join error: {e}")),
            }
        }
        "get_recording_details" => {
            let id = args
                .get("id")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            if id.is_empty() {
                return tool_err("Missing required parameter: id");
            }
            let storage = state.storage.clone();
            let lookup_id = id.clone();
            match tokio::task::spawn_blocking(move || storage.get_recording(&lookup_id)).await {
                Ok(Ok(Some(rec))) => tool_ok(json!({
                    "recording": rec,
                    "downloadPath": format!("/files/{}", rec.id)
                })),
                Ok(Ok(None)) => tool_err(format!("Recording not found: {id}")),
                Ok(Err(e)) => tool_err(e),
                Err(e) => tool_err(format!("Task join error: {e}")),
            }
        }
        "update_recording_notes" => {
            let id = args
                .get("id")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            if id.is_empty() {
                return tool_err("Missing required parameter: id");
            }
            let notes = args.get("notes").and_then(|v| v.as_str()).map(str::to_string);
            let tags = args.get("tags").and_then(|v| {
                v.as_array().map(|arr| {
                    arr.iter()
                        .filter_map(|x| x.as_str().map(str::to_string))
                        .collect::<Vec<_>>()
                })
            });
            let storage = state.storage.clone();
            match tokio::task::spawn_blocking(move || {
                storage.update_recording_notes(&id, notes.as_deref(), tags)
            })
            .await
            {
                Ok(Ok(rec)) => tool_ok(json!({ "recording": rec })),
                Ok(Err(e)) => tool_err(e),
                Err(e) => tool_err(format!("Task join error: {e}")),
            }
        }
        "start_recording" => {
            let course_json = serde_json::to_string(&args).unwrap_or_else(|_| "{}".to_string());
            let controller = state.controller.clone();
            match tokio::task::spawn_blocking(move || controller.start_recording(&course_json))
                .await
            {
                Ok(Ok(rec)) => tool_ok(json!({ "recording": rec })),
                Ok(Err(e)) => tool_err(e),
                Err(e) => tool_err(format!("Task join error: {e}")),
            }
        }
        "stop_recording" => {
            let controller = state.controller.clone();
            match tokio::task::spawn_blocking(move || controller.stop_recording()).await {
                Ok(Ok(rec)) => tool_ok(json!({ "recording": rec })),
                Ok(Err(e)) => tool_err(e),
                Err(e) => tool_err(format!("Task join error: {e}")),
            }
        }
        "sync_schedule" => {
            let url = match args.get("source_url").and_then(Value::as_str) {
                Some(raw_url) => {
                    let resolved = match resolve_schedule_source_url(raw_url) {
                        Ok(u) => u,
                        Err(e) => return tool_err(e),
                    };
                    let parsed = match reqwest::Url::parse(&resolved) {
                        Ok(u) => u,
                        Err(_) => return tool_err("Invalid schedule source URL"),
                    };
                    if let Err(e) = validate_remote_url(&parsed, true) {
                        return tool_err(e);
                    }
                    resolved
                }
                None => {
                    let storage = state.storage.clone();
                    let resolved_stored = tokio::task::spawn_blocking(move || {
                        match storage.load_schedule() {
                            Ok(Some(schedule)) if schedule.source_url.is_empty() => Err(
                                "The current timetable was imported from a file. Provide a schedule URL to sync."
                                    .to_string(),
                            ),
                            Ok(Some(schedule)) => Ok(schedule.source_url),
                            Ok(None) => storage
                                .get_setting("schedule_source_url")
                                .ok()
                                .flatten()
                                .map(|s| s.trim().to_string())
                                .filter(|s| !s.is_empty())
                                .ok_or_else(|| {
                                    "No schedule URL configured. Provide source_url to sync."
                                        .to_string()
                                }),
                            Err(error) => Err(error),
                        }
                    })
                    .await;
                    match resolved_stored {
                        Ok(Ok(u)) => u,
                        Ok(Err(e)) => return tool_err(e),
                        Err(e) => return tool_err(format!("Task join error: {e}")),
                    }
                }
            };
            match fetch_schedule(&url).await {
                Ok(sched) => {
                    let storage = state.storage.clone();
                    let sched_to_save = sched.clone();
                    match tokio::task::spawn_blocking(move || storage.save_schedule(&sched_to_save))
                        .await
                    {
                        Ok(Ok(())) => tool_ok(json!({ "schedule": sched })),
                        Ok(Err(e)) => tool_err(e),
                        Err(e) => tool_err(format!("Task join error: {e}")),
                    }
                }
                Err(e) => tool_err(e),
            }
        }
        other => tool_err(format!("Unknown tool: {other}")),
    }
}

fn tool_definitions() -> Value {
    json!([
        {
            "name": "get_schedule",
            "description": "Returns the synced NUTC weekly class schedule.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "get_current_class",
            "description": "Returns the currently active or upcoming (within 15 min) class based on device local time.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "list_recordings",
            "description": "Lists class recordings stored on the phone, optionally filtered by course_name.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "course_name": { "type": "string" },
                    "limit": { "type": "integer", "default": 50 }
                }
            }
        },
        {
            "name": "get_recording_details",
            "description": "Gets full metadata, notes, tags, and audio download path (/files/{id}) for a recording.",
            "inputSchema": {
                "type": "object",
                "properties": { "id": { "type": "string" } },
                "required": ["id"]
            }
        },
        {
            "name": "update_recording_notes",
            "description": "Updates AI-generated notes or tags on a recording.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "id": { "type": "string" },
                    "notes": { "type": "string" },
                    "tags": { "type": "array", "items": { "type": "string" } }
                },
                "required": ["id"]
            }
        },
        {
            "name": "start_recording",
            "description": "Starts audio recording on the phone, auto-tagging the current class or using optional overrides.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "course_name": { "type": "string" },
                    "teacher": { "type": "string" },
                    "room": { "type": "string" },
                    "slot": { "type": "string" }
                }
            }
        },
        {
            "name": "stop_recording",
            "description": "Stops the active audio recording and saves its duration.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "sync_schedule",
            "description": "Fetches and caches the schedule from a uni-campus-app share link/code or a Personal-NUTC-Eportal dashboard or timetable endpoint.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "source_url": { "type": "string" }
                }
            }
        }
    ])
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::schedule::{TimeSlotRow, UnifiedSchedule};
    use axum::body::Body;
    use axum::http::Request;
    use http_body_util::BodyExt;
    use tower::ServiceExt;

    const TEST_TOKEN: &str = "0123456789abcdef0123456789abcdef";

    struct MockController {
        storage: Arc<Storage>,
    }

    impl RecordingController for MockController {
        fn start_recording(&self, course_json: &str) -> Result<RecordingRecord, String> {
            let v: Value = serde_json::from_str(course_json).unwrap_or_else(|_| json!({}));
            let course_name = v
                .get("course_name")
                .and_then(|x| x.as_str())
                .unwrap_or("Test Course")
                .to_string();
            let rec = RecordingRecord {
                id: "mock-1".to_string(),
                file_path: "/tmp/mock-1.m4a".to_string(),
                course_name,
                teacher: "Prof. Lin".to_string(),
                room: "Room 101".to_string(),
                slot: "1".to_string(),
                started_at: 1700000000,
                duration_ms: 0,
                status: "recording".to_string(),
                notes: String::new(),
                tags: vec![],
            };
            self.storage.insert_recording(&rec)?;
            Ok(rec)
        }

        fn stop_recording(&self) -> Result<RecordingRecord, String> {
            self.storage.complete_recording("mock-1", 5000)
        }
    }

    fn test_state(auth_token: &str, allow_lan: bool) -> Arc<McpState> {
        let storage = Arc::new(Storage::open_in_memory().unwrap());
        storage
            .save_schedule(&UnifiedSchedule {
                school_name: "國立臺中科技大學".to_string(),
                source_url: "test".to_string(),
                synced_at: 1700000000,
                slots: vec![TimeSlotRow {
                    slot: "1".to_string(),
                    time: "08:10~09:00".to_string(),
                    days: vec![None; 7],
                }],
            })
            .unwrap();
        let controller = Arc::new(MockController {
            storage: storage.clone(),
        });
        let (_tx, rx) = watch::channel(false);
        Arc::new(McpState {
            storage,
            controller,
            auth_token: auth_token.to_string(),
            port: 8765,
            allow_lan,
            request_log: Mutex::new(Vec::new()),
            sse_semaphore: Arc::new(Semaphore::new(MAX_CONCURRENT_SSE)),
            shutdown_rx: rx,
        })
    }

    async fn post_mcp(app: &Router, body: Value, token: Option<&str>) -> (StatusCode, Value) {
        let mut builder = Request::builder()
            .method("POST")
            .uri("/mcp")
            .header("host", "127.0.0.1:8765")
            .header("content-type", "application/json");
        if let Some(t) = token {
            builder = builder.header("authorization", format!("Bearer {t}"));
        }
        let req = builder
            .body(Body::from(serde_json::to_vec(&body).unwrap()))
            .unwrap();
        let resp = app.clone().oneshot(req).await.unwrap();
        let status = resp.status();
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        let json: Value = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
        (status, json)
    }

    #[tokio::test]
    async fn test_mcp_initialize_and_tools_list() {
        let app = build_router(test_state(TEST_TOKEN, false));
        let (status, resp) = post_mcp(
            &app,
            json!({"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}),
            Some(TEST_TOKEN),
        )
        .await;
        assert_eq!(status, StatusCode::OK);
        assert_eq!(resp["result"]["serverInfo"]["name"], "lecture-shelf-mcp");

        let (status, tools) = post_mcp(
            &app,
            json!({"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}),
            Some(TEST_TOKEN),
        )
        .await;
        assert_eq!(status, StatusCode::OK);
        assert_eq!(tools["result"]["tools"].as_array().unwrap().len(), 8);
    }

    #[tokio::test]
    async fn test_mcp_schedule_and_recordings_tools() {
        let app = build_router(test_state(TEST_TOKEN, false));
        let (_, start) = post_mcp(
            &app,
            json!({"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"start_recording","arguments":{"course_name":"Demo Course"}}}),
            Some(TEST_TOKEN),
        )
        .await;
        assert_eq!(start["result"]["isError"], false);

        let (_, notes) = post_mcp(
            &app,
            json!({"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"update_recording_notes","arguments":{"id":"mock-1","notes":"Agent summary","tags":["ai"]}}}),
            Some(TEST_TOKEN),
        )
        .await;
        assert_eq!(
            notes["result"]["structuredContent"]["recording"]["notes"],
            "Agent summary"
        );

        let (_, stop) = post_mcp(
            &app,
            json!({"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"stop_recording","arguments":{}}}),
            Some(TEST_TOKEN),
        )
        .await;
        assert_eq!(
            stop["result"]["structuredContent"]["recording"]["status"],
            "completed"
        );
    }

    #[tokio::test]
    async fn test_mcp_bearer_auth_and_origin_host_checks() {
        let app = build_router(test_state(TEST_TOKEN, false));
        let (unauth, _) = post_mcp(
            &app,
            json!({"jsonrpc":"2.0","id":1,"method":"ping"}),
            None,
        )
        .await;
        assert_eq!(unauth, StatusCode::UNAUTHORIZED);

        let (ok, _) = post_mcp(
            &app,
            json!({"jsonrpc":"2.0","id":1,"method":"ping"}),
            Some(TEST_TOKEN),
        )
        .await;
        assert_eq!(ok, StatusCode::OK);

        // Reject browser Origin header
        let origin_req = Request::builder()
            .method("GET")
            .uri("/health")
            .header("host", "127.0.0.1:8765")
            .header("origin", "https://evil.example")
            .body(Body::empty())
            .unwrap();
        let origin_resp = app.clone().oneshot(origin_req).await.unwrap();
        assert_eq!(origin_resp.status(), StatusCode::FORBIDDEN);

        // Reject arbitrary Host header (DNS rebinding)
        let host_req = Request::builder()
            .method("GET")
            .uri("/health")
            .header("host", "rebind.evil.example:8765")
            .body(Body::empty())
            .unwrap();
        let host_resp = app.clone().oneshot(host_req).await.unwrap();
        assert_eq!(host_resp.status(), StatusCode::FORBIDDEN);
    }

    #[tokio::test]
    async fn test_mcp_jsonrpc_validation_and_notifications() {
        let app = build_router(test_state(TEST_TOKEN, false));

        // Invalid JSON -> -32700
        let bad_json_req = Request::builder()
            .method("POST")
            .uri("/mcp")
            .header("host", "127.0.0.1:8765")
            .header("authorization", format!("bearer {TEST_TOKEN}"))
            .body(Body::from("{not-json"))
            .unwrap();
        let resp = app.clone().oneshot(bad_json_req).await.unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        let parsed: Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(parsed["error"]["code"], -32700);

        // Missing jsonrpc -> -32600
        let (status, resp) = post_mcp(&app, json!({"id":1,"method":"ping"}), Some(TEST_TOKEN)).await;
        assert_eq!(status, StatusCode::OK);
        assert_eq!(resp["error"]["code"], -32600);

        // Notification (no id) -> 202 Accepted
        let (status, _) = post_mcp(
            &app,
            json!({"jsonrpc":"2.0","method":"notifications/initialized"}),
            Some(TEST_TOKEN),
        )
        .await;
        assert_eq!(status, StatusCode::ACCEPTED);
    }

    #[tokio::test]
    async fn test_start_rejects_short_token() {
        let storage = Arc::new(Storage::open_in_memory().unwrap());
        let controller = Arc::new(MockController {
            storage: storage.clone(),
        });
        assert!(
            McpServerHandle::start(0, Some("short".to_string()), false, storage, controller)
                .await
                .is_err()
        );
    }
}
