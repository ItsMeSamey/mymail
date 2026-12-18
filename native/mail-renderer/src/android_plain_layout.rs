//! Single-use handoff from a committed image-free preview to its selected reader.
//! The Java holder retains references in the GC graph; synchronized JNI methods own transitions.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JObject, JValue};
use jni::sys::{jboolean, jobject};

const PROJECTED: &str = "Ljava/lang/String;";
const VIEWPORT: &str = "Lorg/smallthingz/blitz/PlainLayoutTransfer$Viewport;";
const LAYOUT: &str = "Ljava/lang/Object;";
const CONFIGURATION: &str = "Landroid/content/res/Configuration;";

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_PlainLayoutTransfer_offerNative(
    mut env: JNIEnv<'_>,
    transfer: JObject<'_>,
    projected: JObject<'_>,
    viewport: JObject<'_>,
    layout: JObject<'_>,
    image_free: jboolean,
) {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<()> {
        if env.get_field(&transfer, "spent", "Z")?.z()? {
            return Ok(());
        }
        let null = JObject::null();
        if image_free != 0 {
            set_offer(&mut env, &transfer, &projected, &viewport, &layout)
        } else {
            set_offer(&mut env, &transfer, &null, &null, &null)
        }
    }));
    if !matches!(result, Ok(Ok(()))) {
        report_failure(&mut env);
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_PlainLayoutTransfer_takeNative(
    mut env: JNIEnv<'_>,
    transfer: JObject<'_>,
    projected: JObject<'_>,
    viewport: JObject<'_>,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jobject> {
        let layout = env.get_field(&transfer, "layout", LAYOUT)?.l()?;
        let matched = if layout.is_null() {
            false
        } else {
            let stored = env.get_field(&transfer, "projected", PROJECTED)?.l()?;
            // Equal text is not necessarily the same projected source.
            if env.is_same_object(&stored, &projected)? {
                let offered = env.get_field(&transfer, "viewport", VIEWPORT)?.l()?;
                matches_viewport(&mut env, &offered, &viewport)?
            } else {
                false
            }
        };
        env.set_field(&transfer, "spent", "Z", JValue::Bool(1))?;
        let null = JObject::null();
        set_offer(&mut env, &transfer, &null, &null, &null)?;
        Ok(if matched { layout.into_raw() } else { null_mut() })
    }));
    match result {
        Ok(Ok(layout)) => layout,
        _ => {
            report_failure(&mut env);
            null_mut()
        }
    }
}

fn set_offer(
    env: &mut JNIEnv<'_>,
    transfer: &JObject<'_>,
    projected: &JObject<'_>,
    viewport: &JObject<'_>,
    layout: &JObject<'_>,
) -> Result<()> {
    env.set_field(transfer, "projected", PROJECTED, JValue::Object(projected))?;
    env.set_field(transfer, "viewport", VIEWPORT, JValue::Object(viewport))?;
    env.set_field(transfer, "layout", LAYOUT, JValue::Object(layout))
}

fn matches_viewport(
    env: &mut JNIEnv<'_>,
    offered: &JObject<'_>,
    selected: &JObject<'_>,
) -> Result<bool> {
    let window = env.get_field(offered, "window", LAYOUT)?.l()?;
    if window.is_null() {
        return Ok(false);
    }
    let other_window = env.get_field(selected, "window", LAYOUT)?.l()?;
    if !env.is_same_object(&window, &other_window)? {
        return Ok(false);
    }
    for name in ["width", "height"] {
        if env.get_field(offered, name, "I")?.i()? != env.get_field(selected, name, "I")?.i()? {
            return Ok(false);
        }
    }
    if env.get_field(offered, "density", "F")?.f()? != env.get_field(selected, "density", "F")?.f()? {
        return Ok(false);
    }
    for name in ["dark", "fit"] {
        if env.get_field(offered, name, "Z")?.z()? != env.get_field(selected, name, "Z")?.z()? {
            return Ok(false);
        }
    }
    let configuration = env.get_field(offered, "configuration", CONFIGURATION)?.l()?;
    let other = env.get_field(selected, "configuration", CONFIGURATION)?.l()?;
    env.call_method(
        &configuration,
        "equals",
        "(Ljava/lang/Object;)Z",
        &[JValue::Object(&other)],
    )?
    .z()
}

fn report_failure(env: &mut JNIEnv<'_>) {
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Plain layout handoff failed");
    }
}
