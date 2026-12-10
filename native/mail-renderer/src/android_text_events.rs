//! Touch focus and span actions around the stock selectable Android TextView.

use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JObject, JObjectArray, JValue};
use jni::sys::jboolean;

const LINK_SPAN: &str = "org/smallthingz/blitz/EmailHtmlView$MessageLinkSpan";
const IMAGE_SPAN: &str = "org/smallthingz/blitz/EmailHtmlView$MessageImageSpan";
const CONTENT_TARGET: &str = "org/smallthingz/blitz/EmailHtmlView$ContentTarget";
const TARGET_DESC: &str = "Lorg/smallthingz/blitz/EmailHtmlView$ContentTarget;";
const LINK_LISTENER: &str = "Lorg/smallthingz/blitz/EmailHtmlView$LinkListener;";
const CONTENT_LISTENER: &str = "Lorg/smallthingz/blitz/EmailHtmlView$ContentTargetListener;";
const STRING: &str = "Ljava/lang/String;";
const ACTION_DOWN: i32 = 0;

fn touch_down(env: &mut JNIEnv, view: &JObject, event: &JObject) -> Result<()> {
    if env.call_method(event, "getActionMasked", "()I", &[])?.i()? != ACTION_DOWN {
        return Ok(());
    }
    let x = env.call_method(event, "getX", "()F", &[])?.f()?;
    let y = env.call_method(event, "getY", "()F", &[])?.f()?;
    env.set_field(view, "pressX", "F", JValue::Float(x))?;
    env.set_field(view, "pressY", "F", JValue::Float(y))?;
    // A selectable link with a click listener owns the whole box. Acquire focus
    // on DOWN so the stock View doesn't consume the first UP just to focus.
    if env.call_method(view, "hasOnClickListeners", "()Z", &[])?.z()?
        && env.call_method(view, "isFocusableInTouchMode", "()Z", &[])?.z()?
        && !env.call_method(view, "isFocused", "()Z", &[])?.z()?
    {
        env.call_method(view, "requestFocus", "()Z", &[])?;
    }
    Ok(())
}

fn first_span<'local>(
    env: &mut JNIEnv<'local>,
    text: &JObject,
    offset: i32,
    span_class: &str,
) -> Result<JObject<'local>> {
    let class = env.find_class(span_class)?;
    let spans = JObjectArray::from(
        env.call_method(
            text,
            "getSpans",
            "(IILjava/lang/Class;)[Ljava/lang/Object;",
            &[JValue::Int(offset), JValue::Int(offset), JValue::Object(&class)],
        )?
        .l()?,
    );
    if env.get_array_length(&spans)? == 0 {
        Ok(JObject::null())
    } else {
        env.get_object_array_element(&spans, 0)
    }
}

fn context_target(env: &mut JNIEnv, view: &JObject, owner: &JObject) -> Result<bool> {
    if env.call_method(view, "getLayout", "()Landroid/text/Layout;", &[])?.l()?.is_null() {
        return Ok(false);
    }
    let text = env.call_method(view, "getText", "()Ljava/lang/CharSequence;", &[])?.l()?;
    if text.is_null() || !env.is_instance_of(&text, "android/text/Spanned")? {
        return Ok(false);
    }
    let x = env.get_field(view, "pressX", "F")?.f()?;
    let y = env.get_field(view, "pressY", "F")?.f()?;
    let offset = env.call_method(
        view,
        "getOffsetForPosition",
        "(FF)I",
        &[JValue::Float(x), JValue::Float(y)],
    )?.i()?;
    if offset < 0 {
        return Ok(false);
    }
    let link = first_span(env, &text, offset, LINK_SPAN)?;
    let image = first_span(env, &text, offset, IMAGE_SPAN)?;
    let source = if image.is_null() {
        JObject::null()
    } else {
        env.get_field(&image, "source", STRING)?.l()?
    };
    if link.is_null() && source.is_null() {
        return Ok(false);
    }
    let (url, label) = if link.is_null() {
        (JObject::null(), JObject::null())
    } else {
        let span = [JValue::Object(&link)];
        let start = env.call_method(&text, "getSpanStart", "(Ljava/lang/Object;)I", &span)?.i()?;
        let end = env.call_method(&text, "getSpanEnd", "(Ljava/lang/Object;)I", &span)?.i()?;
        let sequence = env.call_method(
            &text,
            "subSequence",
            "(II)Ljava/lang/CharSequence;",
            &[JValue::Int(start), JValue::Int(end)],
        )?.l()?;
        let label = env.call_method(&sequence, "toString", "()Ljava/lang/String;", &[])?.l()?;
        (env.get_field(&link, "url", STRING)?.l()?, label)
    };
    let target = env.new_object(
        CONTENT_TARGET,
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V",
        &[JValue::Object(&url), JValue::Object(&label), JValue::Object(&source)],
    )?;
    env.set_field(owner, "contentTarget", TARGET_DESC, JValue::Object(&target))?;
    let listener = env.get_field(owner, "contentTargetListener", CONTENT_LISTENER)?.l()?;
    if listener.is_null() {
        env.call_method(owner, "showContextMenu", "()Z", &[])?.z()
    } else {
        env.call_method(
            &listener,
            "onTarget",
            "(Lorg/smallthingz/blitz/EmailHtmlView$ContentTarget;)Z",
            &[JValue::Object(&target)],
        )?.z()
    }
}

fn link_click(env: &mut JNIEnv, span: &JObject, owner: &JObject) -> Result<()> {
    let listener = env.get_field(owner, "linkListener", LINK_LISTENER)?.l()?;
    if !listener.is_null() {
        let url = env.get_field(span, "url", STRING)?.l()?;
        env.call_method(
            &listener,
            "onLinkClicked",
            "(Ljava/lang/String;)V",
            &[JValue::Object(&url)],
        )?;
    }
    Ok(())
}

fn dispatch<T: Default>(env: &mut JNIEnv, event: impl FnOnce(&mut JNIEnv) -> Result<T>) -> T {
    if let Ok(Ok(result)) = catch_unwind(AssertUnwindSafe(|| event(env))) {
        return result;
    }
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Unable to route message text action");
    }
    T::default()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024MessageTextView_beforeTouch(
    mut env: JNIEnv,
    view: JObject,
    event: JObject,
) {
    dispatch(&mut env, |env| touch_down(env, &view, &event));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024MessageTextView_openContextTarget(
    mut env: JNIEnv,
    view: JObject,
    owner: JObject,
) -> jboolean {
    u8::from(dispatch(&mut env, |env| context_target(env, &view, &owner)))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024MessageLinkSpan_routeClick(
    mut env: JNIEnv,
    span: JObject,
    owner: JObject,
) {
    dispatch(&mut env, |env| link_click(env, &span, &owner));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024MessageLinkSpan_updateDrawState(
    _: JNIEnv,
    _: JObject,
    _: JObject,
) {
    // Deliberately preserve authored link color and decoration. The span
    // handles activation/selection but never applies ClickableSpan's paint.
}
