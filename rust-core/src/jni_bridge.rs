use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};

use chrono::Local;
use jni::objects::{GlobalRef, JClass, JObject, JString, JValue};
use jni::sys::{jint, jlong, jstring};
use jni::{JNIEnv, JavaVM};
use serde_json::{json, Value};

use crate::mcp::{McpServerHandle, McpState, RecordingController};
use crate::schedule::{
    fetch_schedule, match_current_class, parse_schedule_json, CourseSlot, CurrentClassMatch,
    ManualClassChange, MatchKind, UnifiedSchedule,
};
use crate::storage::{build_recording_path_with_options, RecordingRecord, Storage};

struct CoreContext {
    runtime: tokio::runtime::Runtime,
    storage: Arc<Storage>,
    recordings_dir: PathBuf,
    jvm: JavaVM,
    bridge_ref: GlobalRef,
    mcp_handle: Mutex<Option<(McpServerHandle, Arc<McpState>)>>,
}

static CORE: OnceLock<CoreContext> = OnceLock::new();
static INIT_LOCK: Mutex<()> = Mutex::new(());

fn clear_exception_if_any(env: &mut JNIEnv) {
    if matches!(env.exception_check(), Ok(true)) {
        let _ = env.exception_clear();
    }
}

struct JniRecordingController;

impl JniRecordingController {
    fn invoke_bridge(method: &str, arg: Option<&str>) -> Result<RecordingRecord, String> {
        let ctx = CORE.get().ok_or_else(|| "Core not initialized".to_string())?;
        let mut env = ctx
            .jvm
            .attach_current_thread()
            .map_err(|e| format!("Failed to attach JVM thread: {e}"))?;
        let call_res = match arg {
            Some(s) => {
                let j_arg = match env.new_string(s) {
                    Ok(js) => js,
                    Err(e) => {
                        clear_exception_if_any(&mut env);
                        return Err(format!("JNI new_string failed: {e}"));
                    }
                };
                env.call_method(
                    ctx.bridge_ref.as_obj(),
                    method,
                    "(Ljava/lang/String;)Ljava/lang/String;",
                    &[JValue::Object(&j_arg)],
                )
            }
            None => env.call_method(
                ctx.bridge_ref.as_obj(),
                method,
                "()Ljava/lang/String;",
                &[],
            ),
        };
        let res = match call_res {
            Ok(v) => v,
            Err(e) => {
                clear_exception_if_any(&mut env);
                return Err(format!("JNI {method} call failed: {e}"));
            }
        };
        if matches!(env.exception_check(), Ok(true)) {
            let _ = env.exception_clear();
            return Err(format!("JNI {method} threw an exception"));
        }

        let res_obj = match res.l() {
            Ok(o) => o,
            Err(e) => {
                clear_exception_if_any(&mut env);
                return Err(format!("JNI return type error: {e}"));
            }
        };
        if res_obj.is_null() {
            return Err(format!("JNI {method} returned null"));
        }
        let res_str: String = match env.get_string(&JString::from(res_obj)) {
            Ok(s) => s.into(),
            Err(e) => {
                clear_exception_if_any(&mut env);
                return Err(format!("JNI get_string failed: {e}"));
            }
        };
        let val: Value = serde_json::from_str(&res_str)
            .map_err(|e| format!("Invalid JSON from RecordingBridge: {e}"))?;
        if let Some(err) = val.get("error").and_then(|v| v.as_str()) {
            return Err(err.to_string());
        }
        serde_json::from_value::<RecordingRecord>(val.get("recording").cloned().unwrap_or(val))
            .map_err(|e| format!("Failed to decode RecordingRecord: {e}"))
    }
}

impl RecordingController for JniRecordingController {
    fn start_recording(&self, course_json: &str) -> Result<RecordingRecord, String> {
        Self::invoke_bridge("startRecordingFromAgent", Some(course_json))
    }

    fn stop_recording(&self) -> Result<RecordingRecord, String> {
        Self::invoke_bridge("stopRecordingFromAgent", None)
    }
}

fn jstr(env: &mut JNIEnv, s: JString) -> String {
    if s.is_null() {
        return String::new();
    }
    match env.get_string(&s) {
        Ok(java_str) => String::from(java_str),
        Err(_) => {
            clear_exception_if_any(env);
            String::new()
        }
    }
}

fn return_json(env: &mut JNIEnv, val: Value) -> jstring {
    let s = serde_json::to_string(&val)
        .unwrap_or_else(|_| r#"{"ok":false,"error":"serialize"}"#.to_string());
    match env.new_string(s) {
        Ok(js) => js.into_raw(),
        Err(_) => {
            clear_exception_if_any(env);
            std::ptr::null_mut()
        }
    }
}

fn ok_json(data: Value) -> Value {
    json!({ "ok": true, "data": data })
}

fn err_json(msg: impl Into<String>) -> Value {
    json!({ "ok": false, "error": msg.into() })
}

fn jni_guard_string(f: impl FnOnce() -> jstring) -> jstring {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or(std::ptr::null_mut())
}

fn with_core(env: &mut JNIEnv, f: impl FnOnce(&CoreContext, &mut JNIEnv) -> Value) -> jstring {
    let val = match CORE.get() {
        Some(ctx) => f(ctx, env),
        None => err_json("Core not initialized"),
    };
    return_json(env, val)
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_initCore(
    mut env: JNIEnv,
    _class: JClass,
    files_dir: JString,
    recordings_dir: JString,
    bridge: JObject,
) -> jstring {
    jni_guard_string(move || {
        let _init_guard = INIT_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        if CORE.get().is_some() {
            return return_json(&mut env, ok_json(json!({ "alreadyInitialized": true })));
        }
        if bridge.is_null() {
            return return_json(&mut env, err_json("RecordingBridge cannot be null"));
        }
        let files_str = jstr(&mut env, files_dir);
        let rec_str = jstr(&mut env, recordings_dir);
        if files_str.trim().is_empty() || rec_str.trim().is_empty() {
            return return_json(
                &mut env,
                err_json("filesDir and recordingsDir cannot be empty"),
            );
        }
        let files_path = PathBuf::from(files_str.trim());
        let rec_path = PathBuf::from(rec_str.trim());
        if let Err(e) = std::fs::create_dir_all(&rec_path) {
            return return_json(
                &mut env,
                err_json(format!("Cannot create recordings dir: {e}")),
            );
        }
        let db_path = files_path.join("class_recorder.db");
        let storage = match Storage::open(&db_path, rec_path.clone()) {
            Ok(s) => Arc::new(s),
            Err(e) => return return_json(&mut env, err_json(e)),
        };
        let runtime = match tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
        {
            Ok(rt) => rt,
            Err(e) => {
                return return_json(&mut env, err_json(format!("Tokio runtime error: {e}")));
            }
        };
        let jvm = match env.get_java_vm() {
            Ok(vm) => vm,
            Err(e) => {
                clear_exception_if_any(&mut env);
                return return_json(&mut env, err_json(format!("JavaVM error: {e}")));
            }
        };
        let bridge_ref = match env.new_global_ref(bridge) {
            Ok(r) => r,
            Err(e) => {
                clear_exception_if_any(&mut env);
                return return_json(&mut env, err_json(format!("GlobalRef error: {e}")));
            }
        };

        let _ = CORE.set(CoreContext {
            runtime,
            storage,
            recordings_dir: rec_path,
            jvm,
            bridge_ref,
            mcp_handle: Mutex::new(None),
        });

        return_json(&mut env, ok_json(json!({ "initialized": true })))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_getDataVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        CORE.get()
            .map(|ctx| ctx.storage.data_version() as jlong)
            .unwrap_or(0)
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_syncSchedule(
    mut env: JNIEnv,
    _class: JClass,
    source_url: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let url = jstr(env, source_url);
            save_schedule_result(&ctx.storage, ctx.runtime.block_on(fetch_schedule(&url)))
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_importScheduleJson(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
    source_url: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let raw = jstr(env, raw);
            let source_url = jstr(env, source_url);
            save_schedule_result(&ctx.storage, parse_schedule_json(&raw, &source_url))
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_changeManualClass(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let raw = jstr(env, raw);
            if raw.len() > 32 * 1024 { return err_json("Manual class details are too large".to_string()); }
            match serde_json::from_str::<ManualClassChange>(&raw)
                .map_err(|_| "Invalid manual class edit".to_string())
                .and_then(|change| ctx.storage.change_manual_class(&change))
            {
                Ok(schedule) => ok_json(serde_json::to_value(schedule).unwrap_or(Value::Null)),
                Err(error) => err_json(error),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_replaceManualClasses(
    mut env: JNIEnv, _class: JClass, raw: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let raw = jstr(env, raw);
            if raw.len() > 512 * 1024 { return err_json("Screenshot timetable details are too large"); }
            match serde_json::from_str::<Vec<ManualClassChange>>(&raw)
                .map_err(|_| "Invalid screenshot timetable review".to_string())
                .and_then(|changes| ctx.storage.replace_manual_classes(&changes)) {
                    Ok(schedule) => ok_json(serde_json::to_value(schedule).unwrap_or(Value::Null)),
                    Err(error) => err_json(error),
                }
        })
    })
}

fn save_schedule_result(storage: &Storage, result: Result<UnifiedSchedule, String>) -> Value {
    match result.and_then(|schedule| {
        storage.save_schedule(&schedule)?;
        storage.load_schedule()?.ok_or_else(|| "Saved timetable is unavailable".into())
    }) {
        Ok(schedule) => ok_json(serde_json::to_value(schedule).unwrap_or(Value::Null)),
        Err(error) => err_json(error),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_clearSchedule(
    mut env: JNIEnv, _class: JClass,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, _| match ctx.storage.clear_schedule() {
            Ok(()) => ok_json(Value::Null),
            Err(error) => err_json(error),
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_getScheduleJson(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, _| match ctx.storage.load_schedule() {
            Ok(sched) => ok_json(serde_json::to_value(sched).unwrap_or(Value::Null)),
            Err(e) => err_json(e),
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_getCurrentClassJson(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, _| match ctx.storage.load_schedule() {
            Ok(Some(sched)) => {
                let matched = match_current_class(&sched, Local::now().naive_local(), 15);
                ok_json(serde_json::to_value(matched).unwrap_or(Value::Null))
            }
            Ok(None) => ok_json(Value::Null),
            Err(e) => err_json(e),
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_prepareRecording(
    mut env: JNIEnv,
    _class: JClass,
    course_override_json: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let raw_override = jstr(env, course_override_json);
            let override_val: Value = serde_json::from_str(&raw_override).unwrap_or(Value::Null);

            let now_local = Local::now().naive_local();
            let matched: Option<CurrentClassMatch> = if let Some(name) = override_val
                .get("courseName")
                .or_else(|| override_val.get("course_name"))
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
            {
                Some(CurrentClassMatch {
                    kind: MatchKind::Active,
                    slot: override_val
                        .get("slot")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string(),
                    time: String::new(),
                    weekday_index: 0,
                    course: CourseSlot {
                        name: name.to_string(),
                        teacher: override_val
                            .get("teacher")
                            .and_then(|v| v.as_str())
                            .unwrap_or("")
                            .to_string(),
                        room: override_val
                            .get("room")
                            .and_then(|v| v.as_str())
                            .unwrap_or("")
                            .to_string(),
                        color: String::new(),
                    },
                })
            } else {
                ctx.storage
                    .load_schedule()
                    .ok()
                    .flatten()
                    .and_then(|s| match_current_class(&s, now_local, 15))
            };

            let course_name = matched
                .as_ref()
                .map(|m| m.course.name.clone())
                .unwrap_or_else(|| "Uncategorized".to_string());
            let lesson_number = ctx.storage.count_course_recordings(&course_name).unwrap_or(0) + 1;
            let template = ctx.storage.get_setting("filename_template").ok().flatten();
            let date_format = ctx.storage.get_setting("date_format").ok().flatten();
            let path = build_recording_path_with_options(
                &ctx.recordings_dir,
                matched.as_ref(),
                now_local,
                template.as_deref(),
                date_format.as_deref(),
                lesson_number,
            );
            if let Some(parent) = path.parent() {
                if let Err(e) = std::fs::create_dir_all(parent) {
                    return err_json(format!("Failed to create course folder: {e}"));
                }
            }

            let rec = RecordingRecord {
                id: uuid::Uuid::new_v4().to_string(),
                file_path: path.to_string_lossy().to_string(),
                course_name,
                teacher: matched
                    .as_ref()
                    .map(|m| m.course.teacher.clone())
                    .unwrap_or_default(),
                room: matched
                    .as_ref()
                    .map(|m| m.course.room.clone())
                    .unwrap_or_default(),
                slot: matched.as_ref().map(|m| m.slot.clone()).unwrap_or_default(),
                started_at: chrono::Utc::now().timestamp(),
                duration_ms: 0,
                status: "recording".to_string(),
                notes: String::new(),
                tags: vec![],
            };

            match ctx.storage.insert_recording(&rec) {
                Ok(reserved) => ok_json(serde_json::to_value(reserved).unwrap_or(Value::Null)),
                Err(e) => err_json(e),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_assignActiveRecordingCourse(
    mut env: JNIEnv, _class: JClass, id: JString, name: JString, teacher: JString, room: JString, slot: JString,
) -> jstring {
    jni_guard_string(move || with_core(&mut env, |ctx, env| {
        let id = jstr(env, id);
        let name = if name.is_null() { None } else { Some(jstr(env, name)) };
        let teacher = jstr(env, teacher);
        let room = jstr(env, room);
        let slot = jstr(env, slot);
        let course = name.as_deref().map(|n| (n, teacher.as_str(), room.as_str(), slot.as_str()));
        match ctx.storage.assign_active_recording_course(&id, course) {
            Ok(()) => ok_json(Value::Null),
            Err(e) => err_json(e),
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_completeRecording(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    duration_ms: jlong,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let rec_id = jstr(env, id);
            match ctx.storage.complete_recording(&rec_id, duration_ms) {
                Ok(rec) => ok_json(serde_json::to_value(rec).unwrap_or(Value::Null)),
                Err(e) => err_json(e),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_listRecordings(
    mut env: JNIEnv,
    _class: JClass,
    course_filter: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let filter = jstr(env, course_filter);
            let filter_opt = (!filter.trim().is_empty()).then_some(filter.as_str());
            match ctx.storage.list_recordings(filter_opt, 200) {
                Ok(list) => ok_json(serde_json::to_value(list).unwrap_or(Value::Null)),
                Err(e) => err_json(e),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_updateRecordingNotes(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    notes: JString,
    tags_json: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let rec_id = jstr(env, id);
            let notes_str = jstr(env, notes);
            let tags_raw = jstr(env, tags_json);
            let tags: Option<Vec<String>> = if tags_raw.trim().is_empty() {
                None
            } else {
                match serde_json::from_str::<Vec<String>>(&tags_raw) {
                    Ok(parsed) => Some(parsed),
                    Err(e) => return err_json(format!("Invalid tags JSON: {e}")),
                }
            };
            match ctx
                .storage
                .update_recording_notes(&rec_id, Some(&notes_str), tags)
            {
                Ok(rec) => ok_json(serde_json::to_value(rec).unwrap_or(Value::Null)),
                Err(e) => err_json(e),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_captureMark(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    stamp: JString,
    caption: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let id = jstr(env, id);
            let stamp = jstr(env, stamp);
            let caption = jstr(env, caption);
            match ctx.storage.capture_mark(&id, &stamp, &caption) {
                Ok(()) => ok_json(Value::Null),
                Err(e) => err_json(e),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_deleteRecording(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, env| {
            let rec_id = jstr(env, id);
            match ctx.storage.delete_recording(&rec_id) {
                Ok(()) => ok_json(json!({ "deleted": rec_id })),
                Err(e) => err_json(e),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_startMcpServer(
    mut env: JNIEnv,
    _class: JClass,
    port: jint,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, _| {
            let Some(valid_port) = u16::try_from(port).ok().filter(|&p| p > 0) else {
                return err_json("Invalid MCP port: must be between 1 and 65535");
            };
            let existing = {
                let mut guard = ctx.mcp_handle.lock().unwrap_or_else(|e| e.into_inner());
                guard.take()
            };
            if let Some((mut old_handle, _)) = existing {
                ctx.runtime.block_on(old_handle.stop_async());
            }

            let controller = Arc::new(JniRecordingController);
            match ctx.runtime.block_on(McpServerHandle::start(
                valid_port,
                ctx.storage.clone(),
                controller,
            )) {
                Ok((handle, state)) => {
                    let actual_port = handle.port;
                    let replaced = {
                        let mut guard = ctx.mcp_handle.lock().unwrap_or_else(|e| e.into_inner());
                        guard.replace((handle, state))
                    };
                    if let Some((mut prev_handle, _)) = replaced {
                        ctx.runtime.block_on(prev_handle.stop_async());
                    }
                    ok_json(json!({ "running": true, "port": actual_port }))
                }
                Err(e) => err_json(e),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_stopMcpServer(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, _| {
            let existing = {
                let mut guard = ctx.mcp_handle.lock().unwrap_or_else(|e| e.into_inner());
                guard.take()
            };
            if let Some((mut handle, _)) = existing {
                ctx.runtime.block_on(handle.stop_async());
            }
            ok_json(json!({ "running": false }))
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_getMcpStatus(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_guard_string(move || {
        with_core(&mut env, |ctx, _| {
            let snapshot = {
                let guard = ctx.mcp_handle.lock().unwrap_or_else(|e| e.into_inner());
                guard
                    .as_ref()
                    .map(|(handle, state)| (handle.port, state.clone()))
            };
            match snapshot {
                Some((port, state)) => {
                    let logs = ctx
                        .runtime
                        .block_on(async { state.request_log.lock().await.clone() });
                    ok_json(json!({
                        "running": true,
                        "port": port,
                        "recentCalls": logs
                    }))
                }
                None => ok_json(json!({
                    "running": false,
                    "port": 8765,
                    "recentCalls": []
                })),
            }
        })
    })
}

fn set_setting_jni(env: &mut JNIEnv, db_key: &str, json_field: &str, val: JString) -> jstring {
    with_core(env, |ctx, env| {
        let v = jstr(env, val);
        let trimmed = v.trim();
        match ctx.storage.set_setting(db_key, trimmed) {
            Ok(()) => ok_json(json!({ json_field: trimmed })),
            Err(e) => err_json(e),
        }
    })
}

fn get_setting_jni(env: &mut JNIEnv, db_key: &str, json_field: &str) -> jstring {
    with_core(env, |ctx, _| match ctx.storage.get_setting(db_key) {
        Ok(v) => ok_json(json!({ json_field: v.unwrap_or_default() })),
        Err(e) => err_json(e),
    })
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_setFilenameTemplate(
    mut env: JNIEnv,
    _class: JClass,
    template: JString,
) -> jstring {
    jni_guard_string(move || set_setting_jni(&mut env, "filename_template", "template", template))
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_getFilenameTemplate(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_guard_string(move || get_setting_jni(&mut env, "filename_template", "template"))
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_setDateFormat(
    mut env: JNIEnv,
    _class: JClass,
    date_format: JString,
) -> jstring {
    jni_guard_string(move || set_setting_jni(&mut env, "date_format", "dateFormat", date_format))
}

#[no_mangle]
pub extern "system" fn Java_com_ryno_classrecorder_core_RustCore_getDateFormat(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_guard_string(move || get_setting_jni(&mut env, "date_format", "dateFormat"))
}
