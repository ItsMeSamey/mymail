//! JNI owns only conversion between the current Java queue objects and Rust.
//! No SQLite calls, account lookups, retries, or transport from this boundary.
mod slots;

use core::ptr::null_mut;
use jni_sys::{jclass, jlong, jobjectArray, jstring, JNIEnv};
use mail_backend::pending_commands::{decode, encode, Record};
use crate::buffers::{env_table, exception_pending, throw_new};

use jni_sys::{jboolean, jint, JNI_TRUE};
use mail_backend::pending_commands::replay;

use mail_backend::pending_commands::transfer::{roots, Flavor, Journal, Resume};

use mail_backend::pending_commands::actions::{trash_route, Action, Plan, Selection, TrashRoute};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_trashRouteV1(
    _env: *mut JNIEnv, _owner: jclass, already: jboolean, spam: jboolean, local: jboolean,
    on_delete: jboolean, remote_uid: jboolean, mark_read: jboolean, supported: jint,
) -> jint {
    let capability = match supported { 0 => Some(false), 1 => Some(true), _ => None };
    trash_route(already == JNI_TRUE, spam == JNI_TRUE, local == JNI_TRUE, on_delete == JNI_TRUE,
        remote_uid == JNI_TRUE, mark_read == JNI_TRUE, capability) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_localActionV1(
    _env: *mut JNIEnv, _owner: jclass, action: jint, route: jint, same: jboolean,
    remote_uid: jboolean, remote_folders: jboolean, outbox: jboolean, drafts: jboolean,
    trash: jboolean, immediate: jboolean,
) -> jint {
    let action = match action {
        1 => Action::Move, 2 => Action::Copy, 3 => Action::Spam, 4 => Action::Archive,
        5 => Action::Trash, 6 => Action::Permanent, _ => return Plan::Reject as jint,
    };
    let route = match route {
        0 => TrashRoute::Local, 1 => TrashRoute::Move, 2 => TrashRoute::MoveRead,
        _ => return Plan::Reject as jint,
    };
    Selection {
        same: same == JNI_TRUE, remote_uid: remote_uid == JNI_TRUE, remote_folders: remote_folders == JNI_TRUE,
        outbox: outbox == JNI_TRUE, drafts: drafts == JNI_TRUE, trash: trash == JNI_TRUE, immediate: immediate == JNI_TRUE,
    }.plan(action, route) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_transferV1(
    _env: *mut JNIEnv, _owner: jclass, flavor: jint, held: jboolean, started: jboolean, omitted: jboolean,
    mapped: jboolean, matched: jboolean, unique: jboolean, targets: jboolean, validity: jlong,
) -> jint {
    let Some(f) = Flavor::from_wire(flavor) else { return Resume::Hold as jint; };
    f.resume(Journal {
        held: held == JNI_TRUE, started: started == JNI_TRUE, without_map: omitted == JNI_TRUE,
        has_map: mapped == JNI_TRUE, same_sources: matched == JNI_TRUE, unique_targets: unique == JNI_TRUE,
        has_targets: targets == JNI_TRUE, validity,
    }) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_publicationV1(
    _env: *mut JNIEnv, _owner: jclass, flavor: jint, unread: jboolean, starred: jboolean,
) -> jint {
    Flavor::from_wire(flavor).map_or(-1, |f| f.publication(unread == JNI_TRUE, starred == JNI_TRUE))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_rootsV1(
    env: *mut JNIEnv, _owner: jclass, pairs: jni_sys::jlongArray,
) -> jint {
    unsafe {
        if pairs.is_null() { return -1; }
        let jni = env_table(env);
        let len = jni.GetArrayLength.unwrap()(env, pairs);
        if len == 0 { return 0; }
        let ptr = jni.GetLongArrayElements.unwrap()(env, pairs, null_mut());
        if ptr.is_null() { return -1; }
        let result = roots(core::slice::from_raw_parts_mut(ptr, len as usize));
        jni.ReleaseLongArrayElements.unwrap()(env, pairs, ptr, 0);
        result.map_or(-1, |n| n as jint)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_beginV1(
    env: *mut JNIEnv, _owner: jclass, name: jstring,
    mutation: jboolean, held: jboolean, affected: jboolean, reported: jboolean,
) -> jint {
    let Some(name) = (unsafe { string(env, name) }) else { return replay::Action::Block as jint; };
    replay::begin(&name, mutation == JNI_TRUE, held == JNI_TRUE, affected == JNI_TRUE, reported == JNI_TRUE) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_settleV1(
    _env: *mut JNIEnv, _owner: jclass, mutation: jboolean, event: jint,
) -> jint {
    replay::settle(mutation == JNI_TRUE, event) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_appendV1(
    _env: *mut JNIEnv, _owner: jclass, stage: jint, observed: jboolean,
) -> jint {
    replay::append(stage, observed == JNI_TRUE) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_afterDeleteV1(
    _env: *mut JNIEnv, _owner: jclass, outbox: jboolean, local: jboolean, synced: jboolean,
    immediate: jboolean, policy: jint, mark_read: jboolean, capability: jint,
) -> jint {
    replay::after_delete(outbox == JNI_TRUE, local == JNI_TRUE, synced == JNI_TRUE,
        immediate == JNI_TRUE, policy, mark_read == JNI_TRUE, capability) as jint
}

unsafe fn units(env: *mut JNIEnv, value: jstring) -> Option<Vec<u16>> {
    if value.is_null() { return None; }
    unsafe {
        let jni = env_table(env);
        let n = jni.GetStringLength.unwrap()(env, value);
        let mut out = vec![0; n as usize];
        if n != 0 {
            jni.GetStringRegion.unwrap()(env, value, 0, n, out.as_mut_ptr());
            if exception_pending(env) { return None; }
        }
        Some(out)
    }
}

unsafe fn string(env: *mut JNIEnv, value: jstring) -> Option<String> {
    String::from_utf16(&unsafe { units(env, value)? }).ok()
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_draftInspectV1(
    _env: *mut JNIEnv, _owner: jclass, present: jboolean, deleted: jboolean, body: jboolean, successor: jint,
    identity: jboolean, local: jboolean, uid_matches: jboolean,
) -> jint {
    let next = match successor { 0 => Some(false), 1 => Some(true), _ => None };
    mail_backend::pending_commands::draft::inspect(
        present == JNI_TRUE, deleted == JNI_TRUE, body == JNI_TRUE, next,
        identity == JNI_TRUE, local == JNI_TRUE, uid_matches == JNI_TRUE,
    ) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_draftProbeV1(
    _env: *mut JNIEnv, _owner: jclass, unchanged: jboolean, found: jboolean,
    started: jboolean, deleted: jboolean, body: jboolean,
) -> jint {
    mail_backend::pending_commands::draft::after_probe(
        unchanged == JNI_TRUE, found == JNI_TRUE, started == JNI_TRUE, deleted == JNI_TRUE, body == JNI_TRUE,
    ) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_draftSuccessorV1(
    env: *mut JNIEnv, _owner: jclass, id: jlong, data: jstring, folder: jlong, revision: jlong,
    identity: jstring, predecessor: jlong, previous: jstring,
) -> jstring {
    use mail_backend::pending_commands::draft::{successor, Cleanup, Successor};
    unsafe {
        let Some(json) = string(env, data) else {
            return if exception_pending(env) { null_mut() } else { invalid(env) };
        };
        let cleanup = if identity.is_null() { None } else {
            let Some(revision) = units(env, identity) else { return null_mut() };
            let predecessor_identity = units(env, previous);
            if exception_pending(env) { return null_mut(); }
            Some(Cleanup { revision, predecessor, predecessor_identity })
        };
        match successor(id, &json, folder, revision, cleanup) {
            Ok(Successor::Skip) => null_mut(),
            Ok(Successor::Match) => data,
            Ok(Successor::Rewrite(value)) => {
                let encoded: Vec<u16> = value.encode_utf16().collect();
                let Ok(size) = encoded.len().try_into() else { return invalid(env) };
                env_table(env).NewString.unwrap()(env, encoded.as_ptr(), size)
            }
            Err(_) => invalid(env),
        }
    }
}

unsafe fn marshal(env: *mut JNIEnv, id: jlong, name: jstring, fields: jobjectArray) -> Option<jstring> {
    if fields.is_null() { return None; }
    unsafe {
        let jni = env_table(env);
        let n = jni.GetArrayLength.unwrap()(env, fields);
        let mut values = Vec::with_capacity(n as usize);
        for i in 0..n {
            let field = jni.GetObjectArrayElement.unwrap()(env, fields, i);
            if exception_pending(env) { return None; }
            if field.is_null() {
                values.push(None);
            } else {
                let units = units(env, field);
                jni.DeleteLocalRef.unwrap()(env, field);
                values.push(Some(units?));
            }
        }
        let mut reader = slots::Reader(values.into_iter());
        let json = if name.is_null() {
            reader.scope()??.to_json()
        } else {
            let command = reader.command(&string(env, name)?)?;
            encode(&Record { database_id: id, command }).data
        };
        if reader.0.len() != 0 { return None; }
        let text: Vec<u16> = json.encode_utf16().collect();
        Some(jni.NewString.unwrap()(env, text.as_ptr(), text.len().try_into().ok()?))
    }
}

unsafe fn unmarshal(env: *mut JNIEnv, id: jlong, name: jstring, json: jstring) -> Option<jobjectArray> {
    unsafe {
        let record = decode(id, &string(env, name)?, &string(env, json)?).ok()?;
        output_slots(env, slots::pack(record.command))
    }
}

unsafe fn output_slots(env: *mut JNIEnv, values: Vec<Option<Vec<u16>>>) -> Option<jobjectArray> {
    unsafe {
        let jni = env_table(env);
        let cls = jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr());
        if cls.is_null() { return None; }
        let out = jni.NewObjectArray.unwrap()(env, values.len().try_into().ok()?, cls, null_mut());
        if out.is_null() { return None; }
        for (i, value) in values.into_iter().enumerate() {
            let Some(v) = value else { continue };
            let field = jni.NewString.unwrap()(env, v.as_ptr(), v.len().try_into().ok()?);
            if field.is_null() { return None; }
            jni.SetObjectArrayElement.unwrap()(env, out, i as i32, field);
            jni.DeleteLocalRef.unwrap()(env, field);
            if exception_pending(env) { return None; }
        }
        Some(out)
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_emptyReviewV1(
    _: *mut JNIEnv, _: jclass, displayed: jlong, target: jlong, found: jboolean, matches: jboolean,
) -> jint {
    mail_backend::pending_commands::review::empty_disposition(displayed, target, found == JNI_TRUE, matches == JNI_TRUE)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_reviewRecipeV1(
    env: *mut JNIEnv, _: jclass, empty: jboolean,
) -> jstring {
    use mail_backend::pending_commands::review::{EMPTY_PROOF, HELD_PROOF};
    let plan = if empty == JNI_TRUE { EMPTY_PROOF } else { HELD_PROOF };
    let units: Vec<u16> = plan.encode_utf16().collect();
    unsafe { env_table(env).NewString.unwrap()(env, units.as_ptr(), units.len() as i32) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_reviewV1(
    env: *mut JNIEnv, _owner: jclass, id: jlong, name: jstring,
    data: jstring, folder: jlong, generation: jstring,
) -> jobjectArray {
    use mail_backend::pending_commands::review::{project, Review};
    let number = |n: i64| Some(n.to_string().encode_utf16().collect::<Vec<_>>());
    unsafe {
        let Some(kind) = string(env, name) else {
            return if exception_pending(env) { null_mut() } else { invalid(env) };
        };
        let Some(json) = string(env, data) else {
            return if exception_pending(env) { null_mut() } else { invalid(env) };
        };
        let Ok(record) = decode(id, &kind, &json) else { return invalid(env) };
        let seed = units(env, generation);
        if exception_pending(env) { return null_mut(); }
        let values = match project(record, folder, seed) {
            None => return null_mut(),
            Some(Review::Bind) => Vec::new(),
            Some(Review::Empty { operation, folder, server }) =>
                vec![number(operation as i64), number(folder), server],
            Some(Review::Held { operation, disposition, source, destination, first_uid, count, canonical, archive_as }) =>
                vec![number(operation as i64), number(disposition as i64), source, destination,
                    first_uid, number(count as i64), Some(canonical.encode_utf16().collect()), archive_as],
        };
        output_slots(env, values).unwrap_or_else(|| if exception_pending(env) { null_mut() } else { invalid(env) })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_flagBatchV1(
    env: *mut JNIEnv, _owner: jclass, name: jstring, threads: jboolean, value: jboolean, count: jint,
) -> jobjectArray {
    use mail_backend::pending_commands::flags::batch;
    unsafe {
        let Some(name) = string(env, name) else {
            return if exception_pending(env) { null_mut() } else { invalid(env) };
        };
        let Some(pair) = batch(&name, threads == JNI_TRUE, value == JNI_TRUE, count) else {
            throw_new(env, c"java/lang/IllegalArgumentException", c"Invalid flag selection");
            return null_mut();
        };
        let values = pair.into_iter().map(|s| Some(s.encode_utf16().collect())).collect();
        output_slots(env, values).unwrap_or_else(|| if exception_pending(env) { null_mut() } else { invalid(env) })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_journalPlanV1(
    env: *mut JNIEnv, _owner: jclass,
) -> jni_sys::jbyteArray {
    use mail_backend::pending_commands::local_journal::PLANS;
    unsafe {
        let jni = env_table(env);
        let count = PLANS.len() as jint;
        let out = jni.NewByteArray.unwrap()(env, count);
        if !out.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, out, 0, count, PLANS.as_ptr().cast());
        }
        out
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_markAllReadV1(
    env: *mut JNIEnv, _owner: jclass,
) -> jstring {
    let units: Vec<u16> = mail_backend::pending_commands::flags::MARK_ALL_READ.encode_utf16().collect();
    unsafe { env_table(env).NewString.unwrap()(env, units.as_ptr(), units.len() as i32) }
}

unsafe fn invalid<T>(env: *mut JNIEnv) -> *mut T {
    // Do not include UIDs, mailbox details or raw queue records in exceptions.
    unsafe { throw_new(env, c"java/lang/IllegalArgumentException", c"Invalid pending command record"); }
    null_mut()
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_encodeV1(
    env: *mut JNIEnv, _owner: jclass, id: jlong, name: jstring, fields: jobjectArray,
) -> jstring {
    unsafe { marshal(env, id, name, fields).unwrap_or_else(|| invalid(env)) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_PendingCommandSerializer_decodeV1(
    env: *mut JNIEnv, _owner: jclass, id: jlong, name: jstring, json: jstring,
) -> jobjectArray {
    unsafe { unmarshal(env, id, name, json).unwrap_or_else(|| invalid(env)) }
}
