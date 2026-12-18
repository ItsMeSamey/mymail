//! Per-generation render decisions and first-frame commit. The host owns Android
//! measurement, work queues, and actual View mounting.

use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::{Error, Result};
use jni::objects::{JObject, JValue};
use jni::sys::{jboolean, jint, jlong, jobject};

use crate::android_message_request::{
    HANDOFF, LISTENER, PROJECTION, REQUEST, SPANS, TRANSFER, UNSUPPORTED, WIRE,
    clear_slot, entry, finish_request, take_wire,
};

const DOCUMENT: &str = "Lorg/smallthingz/blitz/EmailHtmlView$Document;";
const PLAN: &str = "Lorg/smallthingz/blitz/TablePlan;";
const PICTURES: &str = "[Lorg/smallthingz/blitz/MailImageBatch$Picture;";
const VIEWPORT: &str = "Lorg/smallthingz/blitz/PlainLayoutTransfer$Viewport;";
const SELECTED: &str = "org/smallthingz/blitz/MessageBodyView$LayoutProjection";

fn is_current(env: &mut JNIEnv<'_>, view: &JObject<'_>, token: jlong) -> Result<bool> {
    Ok(env.get_field(view, "generation", "J")?.j()? == token)
}

fn has_spans(env: &mut JNIEnv<'_>, document: &JObject<'_>) -> Result<bool> {
    Ok(!env.get_field(document, "spans", SPANS)?.l()?.is_null())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_isCurrent(
    mut env: JNIEnv<'_>, view: JObject<'_>, token: jlong,
) -> jboolean {
    entry(&mut env, 0, |env| is_current(env, &view, token).map(u8::from))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_needsTransferViewport(
    mut env: JNIEnv<'_>, _view: JObject<'_>, request: JObject<'_>, remote: jboolean,
) -> jboolean {
    entry(&mut env, 0, |env| {
        Ok(u8::from(remote == 0 && !env.get_field(&request, "transfer", TRANSFER)?.l()?.is_null()))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_captureRenderFlags(
    mut env: JNIEnv<'_>, view: JObject<'_>, request: JObject<'_>, fit: jboolean, remote: jboolean,
) -> jint {
    entry(&mut env, 0, |env| {
        let projection = env.get_field(&request, "projection", PROJECTION)?.l()?;
        if projection.is_null() || !env.call_method(&view, "useWindowedTables", "()Z", &[])?.z()? {
            return Ok(0);
        }
        let spans = !env.get_field(&request, "preview", "Z")?.z()? && fit != 0
            && env.call_method(&view, "hasExtendedTableFallback", "()Z", &[])?.z()?;
        let retained = env.is_instance_of(&projection, SELECTED)? && remote == 0;
        Ok((i32::from(spans) * 2) | (i32::from(retained) * 4))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_beginLayoutHandoff(
    mut env: JNIEnv<'_>, _view: JObject<'_>, request: JObject<'_>, selected: jboolean,
) -> jobject {
    entry(&mut env, null_mut(), |env| {
        let handoff = if selected != 0 {
            let projection = env.get_field(&request, "projection", PROJECTION)?.l()?;
            env.call_method(
                &projection, "beginHandoff", "()Lorg/smallthingz/blitz/MessageBodyView$LayoutHandoff;", &[],
            )?.l()?
        } else {
            JObject::null()
        };
        env.set_field(&request, "handoff", HANDOFF, JValue::Object(&handoff))?;
        Ok(handoff.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_stageRetainedWire(
    mut env: JNIEnv<'_>, _view: JObject<'_>, document: JObject<'_>, needs_window: jboolean,
    wire: JObject<'_>, handoff: JObject<'_>,
) {
    entry(&mut env, (), |env| {
        if (needs_window != 0 || has_spans(env, &document)?) && !wire.is_null() && !handoff.is_null()
            && env.call_method(&wire, "retainedBytes", "()J", &[])?.j()? <= 96 * 1024
        {
            env.call_method(
                &handoff, "stage", "(Lorg/smallthingz/blitz/EmailHtmlView$LayoutWire;)V",
                &[JValue::Object(&wire)],
            )?;
        }
        Ok(())
    });
}

fn frame_current(env: &mut JNIEnv<'_>, view: &JObject<'_>, frame: &JObject<'_>) -> Result<bool> {
    let token = env.get_field(frame, "token", "J")?.j()?;
    is_current(env, view, token)
}

fn unsupported(env: &mut JNIEnv<'_>, view: &JObject<'_>, frame: &JObject<'_>) -> Result<()> {
    if !frame_current(env, view, frame)? {
        return Ok(());
    }
    let request = env.get_field(frame, "request", REQUEST)?.l()?;
    take_wire(env, &request)?;
    let document = env.get_field(frame, "document", DOCUMENT)?.l()?;
    let factory = if has_spans(env, &document)? { "tableRowSpan" } else { "tableBudgetExceeded" };
    let error = env.call_static_method(
        UNSUPPORTED, factory, "()Lorg/smallthingz/blitz/UnsupportedDocumentException;", &[],
    )?.l()?;
    if env.get_field(frame, "committed", "Z")?.z()? || env.get_field(&request, "listener", LISTENER)?.l()?.is_null() {
        env.call_method(
            view, "onWindowedTableLost", "(Lorg/smallthingz/blitz/UnsupportedDocumentException;)V",
            &[JValue::Object(&error)],
        )?;
        Ok(())
    } else {
        finish_request(env, &request, &error)
    }
}

fn ready(env: &mut JNIEnv<'_>, view: &JObject<'_>, frame: &JObject<'_>) -> Result<()> {
    if !frame_current(env, view, frame)? || env.get_field(frame, "committed", "Z")?.z()? {
        return Ok(());
    }
    let request = env.get_field(frame, "request", REQUEST)?.l()?;
    let document = env.get_field(frame, "document", DOCUMENT)?.l()?;
    let spans = has_spans(env, &document)?;
    if spans && !env.call_method(view, "useWindowedTables", "()Z", &[])?.z()? {
        return unsupported(env, view, frame);
    }
    env.set_field(frame, "committed", "Z", JValue::Bool(1))?;
    env.set_field(&request, "committedSpan", "Z", JValue::Bool(u8::from(spans)))?;
    let wire = take_wire(env, &request)?;
    env.set_field(&request, "committingWire", WIRE, JValue::Object(&wire))?;
    let result = finish_request(env, &request, &JObject::null());
    // The borrowed wire is visible only while the listener is executing, even if it throws.
    let pending = env.exception_occurred()?;
    if pending.is_null() {
        clear_slot(env, &request, "committingWire", WIRE)?;
        return result;
    }
    env.exception_clear()?;
    let _ = clear_slot(env, &request, "committingWire", WIRE);
    if env.exception_check()? {
        env.exception_clear()?;
    }
    env.throw(pending)?;
    Err(Error::JavaException)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_firstFrameReady(
    mut env: JNIEnv<'_>, view: JObject<'_>, frame: JObject<'_>,
) {
    entry(&mut env, (), |env| ready(env, &view, &frame));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_firstFrameUnsupported(
    mut env: JNIEnv<'_>, view: JObject<'_>, frame: JObject<'_>,
) {
    entry(&mut env, (), |env| unsupported(env, &view, &frame));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_drawFirstFrame(
    mut env: JNIEnv<'_>, view: JObject<'_>, frame: JObject<'_>,
) {
    entry(&mut env, (), |env| {
        if !frame_current(env, &view, &frame)? {
            return Ok(());
        }
        let images = env.get_field(&frame, "readyImages", PICTURES)?.l()?;
        env.set_field(&frame, "includedImages", "Z", JValue::Bool(u8::from(!images.is_null())))?;
        let plan = env.get_field(&frame, "plan", PLAN)?.l()?;
        let document = env.get_field(&frame, "document", DOCUMENT)?.l()?;
        let geometry = !plan.is_null() || has_spans(env, &document)?;
        let no_listener = JObject::null();
        env.call_method(
            &view, "displayDocument",
            "(Lorg/smallthingz/blitz/EmailHtmlView$Document;[Lorg/smallthingz/blitz/MailImageBatch$Picture;Lorg/smallthingz/blitz/TablePlan;Lorg/smallthingz/blitz/TableViewport$Listener;)V",
            &[JValue::Object(&document), JValue::Object(&images), JValue::Object(&plan),
                JValue::Object(if geometry { &frame } else { &no_listener })],
        )?;
        let viewport = env.get_field(&frame, "viewport", VIEWPORT)?.l()?;
        let request = env.get_field(&frame, "request", REQUEST)?.l()?;
        if !viewport.is_null() && env.get_field(&request, "preview", "Z")?.z()? {
            let transfer = env.get_field(&request, "transfer", TRANSFER)?.l()?;
            let projected = env.get_field(&frame, "projected", "Ljava/lang/String;")?.l()?;
            let sources = jni::objects::JObjectArray::from(env.get_field(&document, "images", "[Ljava/lang/String;")?.l()?);
            let image_free = u8::from(env.get_array_length(&sources)? == 1);
            env.call_method(
                &transfer, "offer", "(Ljava/lang/String;Lorg/smallthingz/blitz/PlainLayoutTransfer$Viewport;Ljava/lang/Object;Z)V",
                &[JValue::Object(&projected), JValue::Object(&viewport), JValue::Object(&document), JValue::Bool(image_free)],
            )?;
        }
        if !geometry {
            ready(env, &view, &frame)?;
        }
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_selectLayoutWire(
    mut env: JNIEnv<'_>, _view: JObject<'_>, request: JObject<'_>, projected: JObject<'_>,
    width: jint, height: jint, density: f32, dark: jboolean, read_selected: jboolean,
) -> jobject {
    entry(&mut env, null_mut(), |env| {
        let viewport = [JValue::Int(width), JValue::Int(height), JValue::Float(density), JValue::Bool(dark)];
        if read_selected != 0 {
            let projection = env.get_field(&request, "projection", PROJECTION)?.l()?;
            let wire = env.call_method(
                &projection, "previousWire", "(IIFZ)Lorg/smallthingz/blitz/EmailHtmlView$LayoutWire;", &viewport,
            )?.l()?;
            if !wire.is_null() && env.call_method(&wire, "matches", "(IIFZ)Z", &viewport)?.z()? {
                return Ok(wire.into_raw());
            }
        }
        env.call_static_method(
            "org/smallthingz/blitz/EmailHtmlView$LayoutWire", "prepare",
            "(Ljava/lang/String;IIFZ)Lorg/smallthingz/blitz/EmailHtmlView$LayoutWire;",
            &[JValue::Object(&projected), viewport[0], viewport[1], viewport[2], viewport[3]],
        )?.l().map(JObject::into_raw)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_admitTablePlan(
    mut env: JNIEnv<'_>, view: JObject<'_>, frame: JObject<'_>, plan: JObject<'_>,
) -> jboolean {
    entry(&mut env, 0, |env| {
        if !frame_current(env, &view, &frame)? {
            return Ok(0);
        }
        if !env.call_method(&view, "useWindowedTables", "()Z", &[])?.z()? {
            unsupported(env, &view, &frame)?;
            return Ok(0);
        }
        env.set_field(&frame, "plan", PLAN, JValue::Object(&plan))?;
        Ok(1)
    })
}
