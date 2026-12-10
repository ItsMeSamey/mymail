//! Reader request transitions. The View owns scheduling and GC-traced references.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JObject, JValue};
use jni::sys::{jboolean, jint, jobject};

const STRING: &str = "Ljava/lang/String;";
const REQUEST: &str = "Lorg/smallthingz/blitz/MessageBodyView$Request;";
const PROJECTION: &str = "Lorg/smallthingz/blitz/MessageBodyView$SourceProjection;";
const HANDOFF: &str = "Lorg/smallthingz/blitz/MessageBodyView$LayoutHandoff;";
const WIRE: &str = "Lorg/smallthingz/blitz/EmailHtmlView$LayoutWire;";
const LISTENER: &str = "Lorg/smallthingz/blitz/MessageBodyView$RenderListener;";
const TRANSFER: &str = "Lorg/smallthingz/blitz/PlainLayoutTransfer;";
const RUNNABLE: &str = "Ljava/lang/Runnable;";

fn entry<'local, T>(
    env: &mut JNIEnv<'local>,
    default: T,
    run: impl FnOnce(&mut JNIEnv<'local>) -> Result<T>,
) -> T {
    match catch_unwind(AssertUnwindSafe(|| run(env))) {
        Ok(Ok(result)) => result,
        _ => {
            if matches!(env.exception_check(), Ok(false)) {
                let _ = env.throw_new("java/lang/IllegalStateException", "Reader request failed");
            }
            default
        }
    }
}

fn clear_slot(env: &mut JNIEnv<'_>, owner: &JObject<'_>, name: &str, signature: &str) -> Result<()> {
    env.set_field(owner, name, signature, JValue::Object(&JObject::null()))
}

fn take_wire<'local>(env: &mut JNIEnv<'local>, request: &JObject<'_>) -> Result<JObject<'local>> {
    let handoff = env.get_field(request, "handoff", HANDOFF)?.l()?;
    clear_slot(env, request, "handoff", HANDOFF)?;
    if handoff.is_null() {
        return Ok(JObject::null());
    }
    env.call_method(&handoff, "take", "()Lorg/smallthingz/blitz/EmailHtmlView$LayoutWire;", &[])?.l()
}

fn discard_handoff(env: &mut JNIEnv<'_>, view: &JObject<'_>) -> Result<()> {
    let request = env.get_field(view, "message", REQUEST)?.l()?;
    if !request.is_null() {
        take_wire(env, &request)?;
    }
    Ok(())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_00024Request_takeWire(
    mut env: JNIEnv<'_>, request: JObject<'_>,
) -> jobject {
    entry(&mut env, null_mut(), |env| take_wire(env, &request).map(JObject::into_raw))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_00024Request_source(
    mut env: JNIEnv<'_>, request: JObject<'_>, allow_spans: jboolean,
) -> jobject {
    entry(&mut env, null_mut(), |env| {
        let html = env.get_field(&request, "html", STRING)?.l()?;
        if string_length(env, &html)? > 1024 * 1024 {
            env.throw_new("org/smallthingz/blitz/UnsupportedDocumentException", "HTML exceeds 1 MiB")?;
            return Ok(null_mut());
        }
        let projection = env.get_field(&request, "projection", PROJECTION)?.l()?;
        if projection.is_null() {
            return Ok(html.into_raw());
        }
        let method = if allow_spans != 0 { "selectedSource" } else { "layoutSource" };
        env.call_method(&projection, method, "()Ljava/lang/String;", &[])?.l().map(JObject::into_raw)
    })
}

fn string_length(env: &mut JNIEnv<'_>, string: &JObject<'_>) -> Result<i32> {
    // String.length counts UTF-16 code units, unlike Rust UTF-8 byte length.
    if string.is_null() {
        env.throw_new("java/lang/NullPointerException", "html")?;
        return Err(jni::errors::Error::JavaException);
    }
    env.call_method(string, "length", "()I", &[])?.i()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_initializeRequest(
    mut env: JNIEnv<'_>,
    view: JObject<'_>,
    request: JObject<'_>,
    block_remote: jboolean,
    transfer: JObject<'_>,
    preview: jboolean,
) {
    entry(&mut env, (), |env| {
        env.set_field(&view, "picturesAllowed", "Z", JValue::Bool(u8::from(block_remote == 0)))?;
        env.set_field(&view, "message", REQUEST, JValue::Object(&request))?;
        if block_remote != 0 {
            let html = env.get_field(&request, "html", STRING)?.l()?;
            if string_length(env, &html)? <= 16_384 {
                env.set_field(&request, "transfer", TRANSFER, JValue::Object(&transfer))?;
                env.set_field(&request, "preview", "Z", JValue::Bool(preview))?;
            }
        }
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_cancelRequestState(
    mut env: JNIEnv<'_>, view: JObject<'_>,
) {
    entry(&mut env, (), |env| {
        let generation = env.get_field(&view, "generation", "J")?.j()?;
        env.set_field(&view, "generation", "J", JValue::Long(generation.wrapping_add(1)))?;
        discard_handoff(env, &view)?;
        clear_slot(env, &view, "deferredPictures", RUNNABLE)
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_grantPictureConsent(
    mut env: JNIEnv<'_>, view: JObject<'_>,
) -> jboolean {
    entry(&mut env, 0, |env| {
        if env.get_field(&view, "message", REQUEST)?.l()?.is_null()
            || env.get_field(&view, "picturesAllowed", "Z")?.z()?
        {
            return Ok(0);
        }
        discard_handoff(env, &view)?;
        env.set_field(&view, "picturesAllowed", "Z", JValue::Bool(1))?;
        Ok(1)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_takeDeferredPictures(
    mut env: JNIEnv<'_>, view: JObject<'_>,
) -> jobject {
    entry(&mut env, null_mut(), |env| {
        if !env.get_field(&view, "picturesAllowed", "Z")?.z()? {
            return Ok(null_mut());
        }
        let task = env.get_field(&view, "deferredPictures", RUNNABLE)?.l()?;
        clear_slot(env, &view, "deferredPictures", RUNNABLE)?;
        Ok(task.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_committingLayoutWire(
    mut env: JNIEnv<'_>, view: JObject<'_>, source: JObject<'_>,
) -> jobject {
    entry(&mut env, null_mut(), |env| {
        let request = env.get_field(&view, "message", REQUEST)?.l()?;
        if !request.is_null() {
            let html = env.get_field(&request, "html", STRING)?.l()?;
            if env.is_same_object(&html, &source)? {
                return env.get_field(&request, "committingWire", WIRE)?.l().map(JObject::into_raw);
            }
        }
        Ok(null_mut())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_finish(
    mut env: JNIEnv<'_>, _view: JObject<'_>, request: JObject<'_>, error: JObject<'_>,
) {
    entry(&mut env, (), |env| {
        if !error.is_null() {
            take_wire(env, &request)?;
        }
        let listener = env.get_field(&request, "listener", LISTENER)?.l()?;
        if !listener.is_null() {
            // This callback can synchronously switch requests.
            clear_slot(env, &request, "listener", LISTENER)?;
            env.call_method(&listener, "onFinished", "(Ljava/lang/Throwable;)V", &[JValue::Object(&error)])?;
        }
        Ok(())
    });
}

const UNSUPPORTED: &str = "org/smallthingz/blitz/UnsupportedDocumentException";
const SPANS: &str = "Lorg/smallthingz/blitz/ViewTree$Spans;";

fn has_projection(env: &mut JNIEnv<'_>, request: &JObject<'_>) -> Result<bool> {
    Ok(!env.get_field(request, "projection", PROJECTION)?.l()?.is_null())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_loadMode(
    mut env: JNIEnv<'_>, _view: JObject<'_>, request: JObject<'_>,
    viewport: JObject<'_>, allow_remote: jboolean,
) -> jint {
    entry(&mut env, 0, |env| {
        if viewport.is_null() && allow_remote == 0 && !env.get_field(&request, "preview", "Z")?.z()? {
            let projection = env.get_field(&request, "projection", PROJECTION)?.l()?;
            if !projection.is_null()
                && env.is_instance_of(&projection, "org/smallthingz/blitz/MessageBodyView$LayoutProjection")?
            {
                return Ok(1);
            }
        } else if !viewport.is_null() && !env.get_field(&request, "preview", "Z")?.z()? {
            return Ok(2);
        }
        Ok(0)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_needsTableWindow(
    mut env: JNIEnv<'_>, view: JObject<'_>, request: JObject<'_>, document: JObject<'_>,
) -> jboolean {
    entry(&mut env, 0, |env| {
        Ok(u8::from(has_projection(env, &request)?
            && env.call_method(&view, "hasExtendedTableFallback", "()Z", &[])?.z()?
            && env.call_method(&document, "exceedsInteractiveTableBudget", "()Z", &[])?.z()?))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_renderMode(
    mut env: JNIEnv<'_>,
    view: JObject<'_>,
    request: JObject<'_>,
    document: JObject<'_>,
    allow_spans: jboolean,
    needs_window: jboolean,
    fit: jboolean,
) -> jint {
    entry(&mut env, 1, |env| {
        if !env.get_field(&document, "spans", SPANS)?.l()?.is_null()
            && (allow_spans == 0 || !env.call_method(&view, "useWindowedTables", "()Z", &[])?.z()?)
        {
            return Ok(1);
        }
        if needs_window == 0 {
            return Ok(0);
        }
        if fit == 0 || env.get_field(&request, "preview", "Z")?.z()?
            || !env.call_method(&view, "useWindowedTables", "()Z", &[])?.z()?
        {
            return Ok(1);
        }
        Ok(2)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_shouldOfferPreview(
    mut env: JNIEnv<'_>, _view: JObject<'_>, request: JObject<'_>, viewport: JObject<'_>,
) -> jboolean {
    entry(&mut env, 0, |env| {
        Ok(u8::from(!viewport.is_null() && env.get_field(&request, "preview", "Z")?.z()?))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_shouldNotifyWindowLost(
    mut env: JNIEnv<'_>, _view: JObject<'_>, request: JObject<'_>, error: JObject<'_>,
) -> jboolean {
    entry(&mut env, 0, |env| {
        Ok(u8::from(env.get_field(&request, "listener", LISTENER)?.l()?.is_null()
            && !error.is_null() && env.is_instance_of(&error, UNSUPPORTED)?
            && (env.get_field(&request, "committedSpan", "Z")?.z()?
                || env.call_method(&error, "isInteractiveTableBudget", "()Z", &[])?.z()?)))
    })
}
