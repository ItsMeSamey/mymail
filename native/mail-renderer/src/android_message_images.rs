//! Message image-source policy. All streams are Android/Java streams, and only
//! an existing caller-provided resolver can open CID or consented remote URLs.
use std::panic::{AssertUnwindSafe, catch_unwind, resume_unwind};

use jni::JNIEnv;
use jni::errors::{Error, Result};
use jni::objects::{JByteArray, JCharArray, JClass, JObject, JObjectArray, JValue};
use jni::sys::{jboolean, jint, jlong, jobject};

const REQUEST: &str = "Lorg/smallthingz/blitz/MessageBodyView$Request;";
const DOCUMENT: &str = "Lorg/smallthingz/blitz/EmailHtmlView$Document;";
const PROVIDER: &str = "Lorg/smallthingz/blitz/MessageBodyView$ImageProvider;";
const BATCH: &str = "Lorg/smallthingz/blitz/MailImageBatch;";
const MAX_IMAGE_BYTES: i32 = 8 * 1024 * 1024;
const BUFFER_SIZE: i32 = 8192;

const VIEW: &str = "org/smallthingz/blitz/EmailHtmlView";
const PRINT: &str = "org/smallthingz/blitz/MessageBodyView$PrintContent";
const PICTURES: &str = "[Lorg/smallthingz/blitz/MailImageBatch$Picture;";

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_00024Images_loadAll(
    mut env: JNIEnv, images: JObject, allow_remote: jboolean, print: jboolean,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        load_all(&mut env, &images, allow_remote != 0, print != 0)
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_00024Images_loadDeferred(
    mut env: JNIEnv, images: JObject,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| load_deferred(&mut env, &images)));
    u8::from(finish(&mut env, result).unwrap_or(false))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_00024Images_publishReady(
    mut env: JNIEnv, images: JObject, first: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if loaded(&mut env, &images)? > 0 {
            let pictures = JObjectArray::from(pictures(&mut env, &images)?);
            let count = env.get_array_length(&pictures)?;
            // The first frame must see a separate snapshot. Arrays.copyOf
            // preserves the source array's Picture[] runtime type.
            let snapshot = env.call_static_method(
                "java/util/Arrays", "copyOf", "([Ljava/lang/Object;I)[Ljava/lang/Object;",
                &[JValue::Object(pictures.as_ref()), JValue::Int(count)],
            )?.l()?;
            env.set_field(&first, "readyImages", PICTURES, JValue::Object(&snapshot))?;
        }
        Ok(())
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_commitPictures(
    mut env: JNIEnv, view: JObject, token: jlong, doc: JObject, first: JObject, images: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if !is_current(&mut env, &view, token)? {
            return Ok(());
        }
        if loaded(&mut env, &images)? > 0 && !env.get_field(&first, "includedImages", "Z")?.z()? {
            update_pictures(&mut env, &view, &doc, &images)?;
        }
        if env.get_field(&images, "deferredCount", "I")?.i()? == 0 {
            return finish_pictures(&mut env, &view, &doc);
        }
        let task = env.call_method(
            &view, "deferredPictureTask",
            "(JLorg/smallthingz/blitz/EmailHtmlView$Document;Lorg/smallthingz/blitz/MessageBodyView$Images;)Ljava/lang/Runnable;",
            &[JValue::Long(token), JValue::Object(&doc), JValue::Object(&images)],
        )?.l()?;
        env.set_field(&view, "deferredPictures", "Ljava/lang/Runnable;", JValue::Object(&task))?;
        let callback = if env.get_field(&view, "picturesAllowed", "Z")?.z()? {
            "startDeferredIfAllowed"
        } else {
            "onRemotePicturesBlocked"
        };
        env.call_method(&view, callback, "()V", &[])?;
        Ok(())
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_commitDeferred(
    mut env: JNIEnv, view: JObject, token: jlong, doc: JObject, images: JObject, changed: jboolean,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if is_current(&mut env, &view, token)? {
            if changed != 0 {
                update_pictures(&mut env, &view, &doc, &images)?;
            }
            finish_pictures(&mut env, &view, &doc)?;
        }
        Ok(())
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_prepareForPrintNative(
    mut env: JNIEnv, _: JClass, context: JObject, html: JObject, width: jint, height: jint,
    inline: JObject, remote: JObject,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let doc = env.call_static_method(
            VIEW, "prepare",
            "(Landroid/content/Context;Ljava/lang/String;IIZ)Lorg/smallthingz/blitz/EmailHtmlView$Document;",
            &[JValue::Object(&context), JValue::Object(&html), JValue::Int(width),
              JValue::Int(height), JValue::Bool(0)],
        )?.l()?;
        let source_array = document_sources(&mut env, &doc)?;
        let decoded = if env.get_array_length(&source_array)? == 1 {
            JObject::null()
        } else {
            let request = env.new_object(
                "org/smallthingz/blitz/MessageBodyView$Request",
                "(Ljava/lang/String;Lorg/smallthingz/blitz/MessageBodyView$ImageProvider;Lorg/smallthingz/blitz/MessageBodyView$ImageProvider;Lorg/smallthingz/blitz/MessageBodyView$RenderListener;Lorg/smallthingz/blitz/MessageBodyView$SourceProjection;)V",
                &[JValue::Object(&html), JValue::Object(&inline), JValue::Object(&remote),
                  JValue::Object(&JObject::null()), JValue::Object(&JObject::null())],
            )?;
            let resources = env.call_method(&context, "getResources", "()Landroid/content/res/Resources;", &[])?.l()?;
            let metrics = env.call_method(&resources, "getDisplayMetrics", "()Landroid/util/DisplayMetrics;", &[])?.l()?;
            let density = env.get_field(&metrics, "density", "F")?.f()?;
            let images = env.new_object(
                "org/smallthingz/blitz/MessageBodyView$Images",
                "(Lorg/smallthingz/blitz/MessageBodyView$Request;Lorg/smallthingz/blitz/EmailHtmlView$Document;FZ)V",
                &[JValue::Object(&request), JValue::Object(&doc), JValue::Float(density), JValue::Bool(1)],
            )?;
            load_all(&mut env, &images, !remote.is_null(), true)?;
            pictures(&mut env, &images)?
        };
        env.new_object(
            PRINT, "(Lorg/smallthingz/blitz/EmailHtmlView$Document;[Lorg/smallthingz/blitz/MailImageBatch$Picture;)V",
            &[JValue::Object(&doc), JValue::Object(&decoded)],
        ).map(JObject::into_raw)
    }));
    finish(&mut env, result).unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_00024PrintContent_applyTo(
    mut env: JNIEnv, print: JObject, view: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let doc = env.get_field(&print, "document", DOCUMENT)?.l()?;
        let pictures = env.get_field(&print, "images", PICTURES)?.l()?;
        env.call_method(
            &view, "displayDocument",
            "(Lorg/smallthingz/blitz/EmailHtmlView$Document;[Lorg/smallthingz/blitz/MailImageBatch$Picture;)V",
            &[JValue::Object(&doc), JValue::Object(&pictures)],
        )?;
        finish_pictures(&mut env, &view, &doc)
    }));
    finish(&mut env, result);
}

fn finish<T>(env: &mut JNIEnv, result: std::thread::Result<Result<T>>) -> Option<T> {
    match result {
        Ok(Ok(value)) => Some(value),
        _ => {
            if matches!(env.exception_check(), Ok(false)) {
                let _ = env.throw_new("java/lang/IllegalStateException", "Mail image acquisition failed");
            }
            None
        }
    }
}

fn is_current(env: &mut JNIEnv, view: &JObject, token: jlong) -> Result<bool> {
    env.call_method(view, "isCurrent", "(J)Z", &[JValue::Long(token)])?.z()
}

fn finish_pictures(env: &mut JNIEnv, view: &JObject, doc: &JObject) -> Result<()> {
    env.call_method(
        view, "finishPictures", "(Lorg/smallthingz/blitz/EmailHtmlView$Document;)V",
        &[JValue::Object(doc)],
    )?;
    Ok(())
}

fn update_pictures(env: &mut JNIEnv, view: &JObject, doc: &JObject, images: &JObject) -> Result<()> {
    let pictures = pictures(env, images)?;
    env.call_method(
        view, "updatePictures",
        "(Lorg/smallthingz/blitz/EmailHtmlView$Document;[Lorg/smallthingz/blitz/MailImageBatch$Picture;)V",
        &[JValue::Object(doc), JValue::Object(&pictures)],
    )?;
    Ok(())
}

fn pictures<'local>(env: &mut JNIEnv<'local>, images: &JObject) -> Result<JObject<'local>> {
    let batch = env.get_field(images, "decoded", BATCH)?.l()?;
    env.get_field(&batch, "pictures", PICTURES)?.l()
}

fn loaded(env: &mut JNIEnv, images: &JObject) -> Result<jint> {
    env.get_field(images, "loadedCount", "I")?.i()
}

fn current_thread<'local>(env: &mut JNIEnv<'local>) -> Result<JObject<'local>> {
    env.call_static_method("java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", &[])?.l()
}

fn interrupted(env: &mut JNIEnv, thread: &JObject) -> Result<bool> {
    env.call_method(thread, "isInterrupted", "()Z", &[])?.z()
}

fn load_all(env: &mut JNIEnv, images: &JObject, allow_remote: bool, print: bool) -> Result<()> {
    let source_array = sources(env, images)?;
    let thread = current_thread(env)?;
    for id in 1..env.get_array_length(&source_array)? {
        if print {
            // Print's loop tests budget before reporting cancellation.
            if env.get_field(images, "remaining", "I")?.i()? <= 0 {
                break;
            }
            if interrupted(env, &thread)? {
                env.throw_new("java/util/concurrent/CancellationException", "")?;
                return Err(Error::JavaException);
            }
        } else if interrupted(env, &thread)? || env.get_field(images, "remaining", "I")?.i()? == 0 {
            break;
        }
        env.with_local_frame(32, |env| load(env, images, &source_array, id, allow_remote))?;
    }
    Ok(())
}

fn load_deferred(env: &mut JNIEnv, images: &JObject) -> Result<bool> {
    let previous = loaded(env, images)?;
    let thread = current_thread(env)?;
    let source_array = sources(env, images)?;
    let total = env.get_field(images, "deferredCount", "I")?.i()?;
    if total > 0 {
        let ids = JCharArray::from(env.get_field(images, "deferred", "[C")?.l()?);
        let remote = provider(env, images, "remote")?;
        for index in 0..total {
            if interrupted(env, &thread)? || env.get_field(images, "remaining", "I")?.i()? == 0 {
                break;
            }
            let mut id = [0];
            env.get_char_array_region(&ids, index, &mut id)?;
            env.with_local_frame(32, |env| {
                let id = i32::from(id[0]);
                let source = env.get_object_array_element(&source_array, id)?;
                read(env, images, id, &source, Some(&remote))
            })?;
        }
    }
    Ok(loaded(env, images)? != previous)
}

fn sources<'local>(env: &mut JNIEnv<'local>, images: &JObject) -> Result<JObjectArray<'local>> {
    let doc = env.get_field(images, "document", DOCUMENT)?.l()?;
    document_sources(env, &doc)
}

fn document_sources<'local>(env: &mut JNIEnv<'local>, doc: &JObject) -> Result<JObjectArray<'local>> {
    Ok(JObjectArray::from(env.get_field(doc, "images", "[Ljava/lang/String;")?.l()?))
}

fn provider<'local>(
    env: &mut JNIEnv<'local>,
    images: &JObject,
    name: &str,
) -> Result<JObject<'local>> {
    let request = env.get_field(images, "request", REQUEST)?.l()?;
    env.get_field(request, name, PROVIDER)?.l()
}

fn has_scheme(env: &mut JNIEnv, source: &JObject, scheme: &str) -> Result<bool> {
    let prefix = env.new_string(scheme)?;
    env.call_method(
        source,
        "regionMatches",
        "(ZILjava/lang/String;II)Z",
        &[
            JValue::Bool(1),
            JValue::Int(0),
            JValue::Object(prefix.as_ref()),
            JValue::Int(0),
            JValue::Int(scheme.len() as i32),
        ],
    )?
    .z()
}

fn load(
    env: &mut JNIEnv, images: &JObject, sources: &JObjectArray, id: jint, allow_remote: bool,
) -> Result<()> {
    let source = env.get_object_array_element(sources, id)?;
    if has_scheme(env, &source, "data:")? {
        read(env, images, id, &source, None)?;
    } else if has_scheme(env, &source, "cid:")? {
        let inline = provider(env, images, "inline")?;
        read(env, images, id, &source, Some(&inline))?;
    } else if has_scheme(env, &source, "https:")? || has_scheme(env, &source, "http:")? {
        let remote = provider(env, images, "remote")?;
        if allow_remote {
            read(env, images, id, &source, Some(&remote))?;
        } else if !remote.is_null() {
            let mut deferred = JCharArray::from(env.get_field(images, "deferred", "[C")?.l()?);
            if deferred.is_null() {
                deferred = env.new_char_array(env.get_array_length(sources)? - 1)?;
                env.set_field(images, "deferred", "[C", JValue::Object(deferred.as_ref()))?;
            }
            let index = env.get_field(images, "deferredCount", "I")?.i()?;
            env.set_char_array_region(&deferred, index, &[id as u16])?;
            env.set_field(images, "deferredCount", "I", JValue::Int(index + 1))?;
        }
    }
    Ok(())
}

fn inline_stream<'local>(env: &mut JNIEnv<'local>, source: &JObject) -> Result<JObject<'local>> {
    let comma = env.call_method(source, "indexOf", "(I)I", &[JValue::Int(i32::from(b','))])?.i()?;
    let payload = env.call_method(
        source, "substring", "(I)Ljava/lang/String;", &[JValue::Int(comma + 1)],
    )?.l()?;
    let charset = env.get_static_field(
        "java/nio/charset/StandardCharsets", "US_ASCII", "Ljava/nio/charset/Charset;",
    )?.l()?;
    let encoded = env.call_method(
        &payload, "getBytes", "(Ljava/nio/charset/Charset;)[B", &[JValue::Object(&charset)],
    )?.l()?;
    let raw = env.new_object(
        "java/io/ByteArrayInputStream", "([B)V", &[JValue::Object(&encoded)],
    )?;
    env.new_object(
        "android/util/Base64InputStream",
        "(Ljava/io/InputStream;I)V",
        &[JValue::Object(&raw), JValue::Int(0)], // android.util.Base64.DEFAULT
    )
}

fn read(
    env: &mut JNIEnv,
    images: &JObject,
    id: jint,
    source: &JObject,
    resolver: Option<&JObject>,
) -> Result<()> {
    let decoded = env.get_field(images, "decoded", BATCH)?.l()?;
    if !env.call_method(&decoded, "canDecode", "(I)Z", &[JValue::Int(id)])?.z()?
        || resolver.is_some_and(|provider| provider.is_null())
    {
        return Ok(());
    }

    let result = (|| {
        let stream = if let Some(resolver) = resolver {
            env.call_method(
                resolver,
                "open",
                "(Ljava/lang/String;)Ljava/io/InputStream;",
                &[JValue::Object(source)],
            )?.l()?
        } else {
            inline_stream(env, source)?
        };
        if stream.is_null() {
            return Ok(());
        }
        let reading = catch_unwind(AssertUnwindSafe(|| read_stream(env, images, &decoded, &stream, id)));
        match reading {
            Ok(result) => close_stream(env, &stream, result),
            Err(panic) => {
                let _ = close_stream(env, &stream, Ok(()));
                resume_unwind(panic);
            }
        }
    })();
    match result {
        Err(Error::JavaException) => {
            let exception = env.exception_occurred()?;
            if exception.is_null() {
                return result;
            }
            env.exception_clear()?;
            if env.is_instance_of(&exception, "java/io/IOException")?
                || env.is_instance_of(&exception, "java/lang/SecurityException")?
            {
                // Unavailable images use the document's alternative text.
                Ok(())
            } else {
                env.throw(exception)?;
                Err(Error::JavaException)
            }
        }
        _ => result,
    }
}

fn close_stream(env: &mut JNIEnv, stream: &JObject, reading: Result<()>) -> Result<()> {
    // Match Java try-with-resources: always close, keeping a read/decode
    // exception primary and attaching an exceptional close as suppressed.
    let primary = if env.exception_check()? {
        let exception = env.exception_occurred()?;
        env.exception_clear()?;
        Some(exception)
    } else {
        None
    };
    let closing = env.call_method(stream, "close", "()V", &[]).map(|_| ());
    if let Some(primary) = primary {
        if matches!(closing, Err(Error::JavaException)) && env.exception_check()? {
            let suppressed = env.exception_occurred()?;
            env.exception_clear()?;
            env.call_method(
                &primary,
                "addSuppressed",
                "(Ljava/lang/Throwable;)V",
                &[JValue::Object(suppressed.as_ref())],
            )?;
        }
        env.throw(primary)?;
        Err(Error::JavaException)
    } else {
        reading.and(closing)
    }
}

fn read_stream(
    env: &mut JNIEnv,
    images: &JObject,
    decoded: &JObject,
    stream: &JObject,
    id: jint,
) -> Result<()> {
    let mut buffer = JByteArray::from(env.get_field(images, "buffer", "[B")?.l()?);
    if buffer.is_null() {
        buffer = env.new_byte_array(BUFFER_SIZE)?;
        env.set_field(images, "buffer", "[B", JValue::Object(buffer.as_ref()))?;
    }
    let remaining = env.get_field(images, "remaining", "I")?.i()?;
    let limit = remaining.min(MAX_IMAGE_BYTES);
    let mut bytes = env.new_byte_array(0)?;
    let mut capacity = 0;
    let mut size = 0;
    let thread = env.call_static_method(
        "java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", &[],
    )?.l()?;
    let arrays = env.find_class("java/util/Arrays")?;
    let system = env.find_class("java/lang/System")?;
    loop {
        let count = env.call_method(stream, "read", "([B)I", &[JValue::Object(buffer.as_ref())])?.i()?;
        if count == -1 {
            break;
        }
        if count > limit - size || env.call_method(&thread, "isInterrupted", "()Z", &[])?.z()? {
            return Ok(());
        }
        let end = size + count;
        if end > capacity {
            capacity = limit.min(end.max(capacity * 2));
            let larger = env.call_static_method(
                &arrays, "copyOf", "([BI)[B",
                &[JValue::Object(bytes.as_ref()), JValue::Int(capacity)],
            )?.l()?;
            env.delete_local_ref(bytes)?;
            bytes = JByteArray::from(larger);
        }
        env.call_static_method(
            &system,
            "arraycopy",
            "(Ljava/lang/Object;ILjava/lang/Object;II)V",
            &[
                JValue::Object(buffer.as_ref()),
                JValue::Int(0),
                JValue::Object(bytes.as_ref()),
                JValue::Int(size),
                JValue::Int(count),
            ],
        )?;
        size = end;
    }
    if size > 0 {
        env.set_field(images, "remaining", "I", JValue::Int(remaining - size))?;
        if env.call_method(
            decoded, "decode", "(I[BI)Z",
            &[JValue::Int(id), JValue::Object(bytes.as_ref()), JValue::Int(size)],
        )?.z()? {
            let loaded = env.get_field(images, "loadedCount", "I")?.i()?;
            env.set_field(images, "loadedCount", "I", JValue::Int(loaded + 1))?;
        }
    }
    Ok(())
}
