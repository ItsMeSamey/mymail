//! Android document mounting and document-scoped picture ownership.
use std::{panic::{AssertUnwindSafe, catch_unwind}, ptr::null_mut};

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JClass, JObject, JObjectArray, JString, JThrowable, JValue};
use jni::sys::{jboolean, jobject, jobjectArray};

use crate::android_layout::{add_view, block_view, float, int, object, style};

const LAYOUT_CLASS: &str = "org/smallthingz/blitz/EmailHtmlView$AndroidLayout";
const LAYOUT: &str = "Lorg/smallthingz/blitz/EmailHtmlView$AndroidLayout;";
const TARGET: &str = "Lorg/smallthingz/blitz/EmailHtmlView$ContentTarget;";
const PLAN: &str = "Lorg/smallthingz/blitz/TablePlan;";
const LISTENER: &str = "Lorg/smallthingz/blitz/TableViewport$Listener;";
const FRAME_PARAMS: &str = "android/widget/FrameLayout$LayoutParams";

fn set_ref(env: &mut JNIEnv, owner: &JObject, name: &str, sig: &str, value: &JObject) -> Result<()> {
    env.set_field(owner, name, sig, JValue::Object(value))
}

fn retire(env: &mut JNIEnv, owner: &JObject) -> Result<()> {
    set_ref(env, owner, "activeLayout", LAYOUT, &JObject::null())
}

fn clear_target(env: &mut JNIEnv, owner: &JObject) -> Result<()> {
    set_ref(env, owner, "contentTarget", TARGET, &JObject::null())
}

fn remove_children(env: &mut JNIEnv, owner: &JObject) -> Result<()> {
    env.call_method(owner, "removeAllViews", "()V", &[])?;
    Ok(())
}

fn show_pictures(env: &mut JNIEnv, layout: &JObject, pictures: &JObjectArray) -> Result<()> {
    env.call_method(
        layout,
        "showPictures",
        "([Lorg/smallthingz/blitz/MailImageBatch$Picture;)V",
        &[JValue::Object(pictures)],
    )?;
    Ok(())
}

fn current_for<'local>(
    env: &mut JNIEnv<'local>, owner: &JObject, doc: &JObject,
) -> Result<Option<JObject<'local>>> {
    let layout = object(env, owner, "activeLayout", LAYOUT)?;
    if layout.is_null() {
        return Ok(None);
    }
    let mounted = object(env, &layout, "documentId", "Ljava/lang/Object;")?;
    let requested = object(env, doc, "identity", "Ljava/lang/Object;")?;
    Ok(env.is_same_object(&mounted, &requested)?.then_some(layout))
}

fn display(
    env: &mut JNIEnv,
    owner: &JObject,
    doc: &JObject,
    pictures: &JObjectArray,
    plan: &JObject,
    listener: &JObject,
) -> Result<()> {
    if listener.is_null()
        && !object(env, doc, "spans", "Lorg/smallthingz/blitz/ViewTree$Spans;")?.is_null()
    {
        let exception = env.call_static_method(
            "org/smallthingz/blitz/UnsupportedDocumentException",
            "tableRowSpan",
            "()Lorg/smallthingz/blitz/UnsupportedDocumentException;",
            &[],
        )?.l()?;
        return env.throw(JThrowable::from(exception));
    }
    clear_target(env, owner)?;
    retire(env, owner)?;

    let body = object(env, doc, "body", "Lorg/smallthingz/blitz/ViewTree$Element;")?;
    if body.is_null() {
        return remove_children(env, owner);
    }
    let layout = env.new_object(
        LAYOUT_CLASS,
        "(Lorg/smallthingz/blitz/EmailHtmlView;Lorg/smallthingz/blitz/EmailHtmlView$Document;)V",
        &[JValue::Object(owner), JValue::Object(doc)],
    )?;
    set_ref(env, owner, "activeLayout", LAYOUT, &layout)?;
    set_ref(env, &layout, "windowedTable", PLAN, plan)?;
    set_ref(env, &layout, "windowListener", LISTENER, listener)?;

    let body_style = style(env, &body)?;
    let params = env.call_method(
        &layout,
        "rootParams",
        "(Lorg/smallthingz/blitz/ViewTree$Style;)Landroid/widget/FrameLayout$LayoutParams;",
        &[JValue::Object(&body_style)],
    )?.l()?;
    let flow = JString::from(object(env, doc, "paragraphFlow", "Ljava/lang/String;")?);
    let flow: String = env.get_string(&flow)?.into();
    let density = float(env, &layout, "density")?;
    let content = block_view(env, &layout, &body, density, &JObject::null(), &flow)?;
    if !pictures.is_null() {
        show_pictures(env, &layout, pictures)?;
    }
    let slots = object(env, &layout, "pendingSlots", "Ljava/util/List;")?;
    if env.call_method(&slots, "isEmpty", "()Z", &[])?.z()? {
        retire(env, owner)?;
    }
    remove_children(env, owner)?;

    let width = int(env, &layout, "widthPx")?;
    if env.get_field(owner, "autoFitWidth", "Z")?.z()? || width <= int(env, doc, "widthPx")? {
        return add_view(env, owner, &content, &params);
    }

    let context = env.call_method(owner, "getContext", "()Landroid/content/Context;", &[])?.l()?;
    let scroll = env.new_object(
        "android/widget/HorizontalScrollView",
        "(Landroid/content/Context;)V",
        &[JValue::Object(&context)],
    )?;
    // Match Java int arithmetic and retain the authored physical margins.
    let content_width = width.wrapping_sub(int(env, &params, "leftMargin")?)
        .wrapping_sub(int(env, &params, "rightMargin")?).max(1);
    env.set_field(&params, "width", "I", JValue::Int(content_width))?;
    env.call_method(&content, "setMinimumWidth", "(I)V", &[JValue::Int(content_width)])?;
    add_view(env, &scroll, &content, &params)?;
    let scroll_params = env.new_object(FRAME_PARAMS, "(II)V", &[JValue::Int(-1), JValue::Int(-2)])?;
    add_view(env, owner, &scroll, &scroll_params)
}

fn finish(env: &mut JNIEnv, result: std::thread::Result<Result<()>>) {
    if !matches!(result, Ok(Ok(()))) {
        fail(env);
    }
}

fn fail(env: &mut JNIEnv) {
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Unable to update the mail view");
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_displayDocument(
    mut env: JNIEnv, owner: JObject, doc: JObject, pictures: JObjectArray,
    plan: JObject, listener: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        display(&mut env, &owner, &doc, &pictures, &plan, &listener)
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_nativeClearDocument(
    mut env: JNIEnv, owner: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        retire(&mut env, &owner)?;
        clear_target(&mut env, &owner)?;
        remove_children(&mut env, &owner)
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_updatePictures(
    mut env: JNIEnv, owner: JObject, doc: JObject, pictures: JObjectArray,
) {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<()> {
        if let Some(layout) = current_for(&mut env, &owner, &doc)? {
            show_pictures(&mut env, &layout, &pictures)?;
        }
        Ok(())
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_finishPictures(
    mut env: JNIEnv, owner: JObject, doc: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<()> {
        if current_for(&mut env, &owner, &doc)?.is_some() {
            retire(&mut env, &owner)?;
        }
        Ok(())
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_nativeFinishStandalonePictures(
    mut env: JNIEnv, owner: JObject, target: JObject, doc: JObject, pictures: JObjectArray,
) {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<()> {
        let active = object(&mut env, &owner, "activeLayout", LAYOUT)?;
        // A document can be mounted again before the former mount's worker
        // completes. The captured layout is the stronger ownership token.
        if active.is_null() || !env.is_same_object(&active, &target)? {
            return Ok(());
        }
        show_pictures(&mut env, &active, &pictures)?;
        if current_for(&mut env, &owner, &doc)?.is_some() {
            retire(&mut env, &owner)?;
        }
        Ok(())
    }));
    finish(&mut env, result);
}

fn capture_picture_sources<'local>(
    env: &mut JNIEnv<'local>, owner: &JObject, doc: &JObject, images: &JObject,
) -> Result<JObject<'local>> {
    if object(env, owner, "activeLayout", LAYOUT)?.is_null() {
        return Ok(JObject::null());
    }
    if images.is_null() || env.call_method(images, "isEmpty", "()Z", &[])?.z()? {
        if current_for(env, owner, doc)?.is_some() {
            retire(env, owner)?;
        }
        return Ok(JObject::null());
    }
    // A caller-supplied Map can execute callbacks. Capture ownership at the
    // original boundary: after isEmpty and before reading individual entries.
    let target = object(env, owner, "activeLayout", LAYOUT)?;
    let image_names = JObjectArray::from(object(env, doc, "images", "[Ljava/lang/String;")?);
    let count = env.get_array_length(&image_names)?;
    let sources = env.new_object_array(count, "[B", JObject::null())?;
    for id in 1..count {
        env.with_local_frame(8, |env| -> Result<()> {
            let source = env.get_object_array_element(&image_names, id)?;
            let data = env.call_method(
                images, "get", "(Ljava/lang/Object;)Ljava/lang/Object;",
                &[JValue::Object(&source)],
            )?.l()?;
            if !data.is_null() && !env.is_instance_of(&data, "[B")? {
                env.throw_new("java/lang/ClassCastException", "Expected picture bytes")?;
                return Err(jni::errors::Error::JavaException);
            }
            env.set_object_array_element(&sources, id, &data)
        })?;
    }
    env.new_object(
        "org/smallthingz/blitz/EmailHtmlView$StandalonePictures",
        "(Lorg/smallthingz/blitz/EmailHtmlView$AndroidLayout;[[B)V",
        &[JValue::Object(&target), JValue::Object(&sources)],
    )
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_nativeCapturePictureSources(
    mut env: JNIEnv, owner: JObject, doc: JObject, images: JObject,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| {
        capture_picture_sources(&mut env, &owner, &doc, &images).map(JObject::into_raw)
    }));
    match result {
        Ok(Ok(request)) => request,
        _ => {
            fail(&mut env);
            null_mut()
        }
    }
}

fn decode_picture_sources<'local>(
    env: &mut JNIEnv<'local>, doc: &JObject, sources: &JObjectArray, density: f32, fit: jboolean,
) -> Result<JObjectArray<'local>> {
    let batch = env.new_object(
        "org/smallthingz/blitz/MailImageBatch",
        "(Lorg/smallthingz/blitz/EmailHtmlView$Document;FZ)V",
        &[JValue::Object(doc), JValue::Float(density), JValue::Bool(fit)],
    )?;
    let thread = env.call_static_method(
        "java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", &[],
    )?.l()?;
    for id in 1..env.get_array_length(sources)? {
        if env.call_method(&thread, "isInterrupted", "()Z", &[])?.z()? {
            break;
        }
        env.with_local_frame(8, |env| -> Result<()> {
            let bytes = env.get_object_array_element(sources, id)?;
            env.call_method(&batch, "decode", "(I[B)Z", &[JValue::Int(id), JValue::Object(&bytes)])?;
            Ok(())
        })?;
    }
    object(env, &batch, "pictures", "[Lorg/smallthingz/blitz/MailImageBatch$Picture;")
        .map(JObjectArray::from)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_nativeDecodePictureSources(
    mut env: JNIEnv, _class: JClass, doc: JObject, sources: JObjectArray, density: f32, fit: jboolean,
) -> jobjectArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        decode_picture_sources(&mut env, &doc, &sources, density, fit).map(JObjectArray::into_raw)
    }));
    match result {
        Ok(Ok(pictures)) => pictures,
        _ => {
            fail(&mut env);
            null_mut()
        }
    }
}
