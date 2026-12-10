//! Android adapter for document preparation and its compact table admission policy.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::{Error, Result};
use jni::objects::{JByteArray, JClass, JObject, JString, JThrowable, JValue};
use jni::sys::{jboolean, jfloat, jint, jobject};

const VIEW: &str = "org/smallthingz/blitz/EmailHtmlView";
const DOCUMENT: &str = "org/smallthingz/blitz/EmailHtmlView$Document";
const RESOLVED: &str = "org/smallthingz/blitz/EmailHtmlView$ResolvedTree";
const TREE: &str = "org/smallthingz/blitz/ViewTree";
const UNSUPPORTED: &str = "org/smallthingz/blitz/UnsupportedDocumentException";
const MAX_HTML: jint = 1024 * 1024;
const MAX_TABLE_PARTS: jint = 600;

fn throw_with_cause<T>(
    env: &mut JNIEnv<'_>,
    class: &str,
    message: &str,
    cause: &JThrowable<'_>,
) -> Result<T> {
    let message = env.new_string(message)?;
    let exception = env.new_object(class, "(Ljava/lang/String;)V", &[JValue::Object(&message)])?;
    env.call_method(
        &exception,
        "initCause",
        "(Ljava/lang/Throwable;)Ljava/lang/Throwable;",
        &[JValue::Object(cause)],
    )?;
    env.throw(JThrowable::from(exception))?;
    Err(Error::JavaException)
}

fn capture_exception<'env>(env: &mut JNIEnv<'env>) -> Result<JThrowable<'env>> {
    let caught = env.exception_occurred()?;
    env.exception_clear()?;
    Ok(caught)
}

fn rethrow<T>(env: &mut JNIEnv<'_>, caught: JThrowable<'_>) -> Result<T> {
    env.throw(caught)?;
    Err(Error::JavaException)
}

fn budget_exception<T>(env: &mut JNIEnv<'_>, factory: &str) -> Result<T> {
    let caught = env
        .call_static_method(UNSUPPORTED, factory, "()Lorg/smallthingz/blitz/UnsupportedDocumentException;", &[])?
        .l()?;
    rethrow(env, JThrowable::from(caught))
}

fn reject_input<T>(env: &mut JNIEnv<'_>) -> Result<T> {
    env.throw_new(UNSUPPORTED, "HTML exceeds 1 MiB")?;
    Err(Error::JavaException)
}

fn render_tree<'env>(
    env: &mut JNIEnv<'env>,
    html: &JString<'_>,
    width: jint,
    height: jint,
    density: jfloat,
    dark: jboolean,
) -> Result<JObject<'env>> {
    if html.is_null() {
        env.throw_new("java/lang/NullPointerException", "html")?;
        return Err(Error::JavaException);
    }
    if env.call_method(html, "length", "()I", &[])?.i()? > MAX_HTML {
        return reject_input(env);
    }

    // Keep the JVM's standard UTF-8 replacement behavior for unpaired UTF-16
    // surrogates; JNI's modified UTF-8 is not the renderer's input format.
    let charset = env
        .get_static_field("java/nio/charset/StandardCharsets", "UTF_8", "Ljava/nio/charset/Charset;")?
        .l()?;
    let bytes = JByteArray::from(
        env.call_method(html, "getBytes", "(Ljava/nio/charset/Charset;)[B", &[JValue::Object(&charset)])?.l()?,
    );
    if env.get_array_length(&bytes)? > MAX_HTML {
        return reject_input(env);
    }

    let result = render_with_fallback(env, html, &bytes, width as f32 / density, height as f32 / density, density, dark);
    match result {
        Err(Error::JavaException) => {
            let caught = capture_exception(env)?;
            if env.is_instance_of(&caught, UNSUPPORTED)?
                || !(env.is_instance_of(&caught, "java/lang/IllegalArgumentException")?
                    || env.is_instance_of(&caught, "java/lang/UnsatisfiedLinkError")?
                    || env.is_instance_of(&caught, "java/lang/NoClassDefFoundError")?)
            {
                return rethrow(env, caught);
            }
            throw_with_cause(env, UNSUPPORTED, "Native document layout unavailable", &caught)
        }
        other => other,
    }
}

fn render_with_fallback<'env>(
    env: &mut JNIEnv<'env>,
    html: &JString<'_>,
    bytes: &JByteArray<'_>,
    width: jfloat,
    height: jfloat,
    density: jfloat,
    dark: jboolean,
) -> Result<JObject<'env>> {
    fn render_args<'local, 'obj>(source: &'obj JObject<'local>, width: jfloat, height: jfloat, density: jfloat, dark: jboolean) -> [JValue<'local, 'obj>; 5] {
        [JValue::Object(source), JValue::Float(width), JValue::Float(height), JValue::Float(density), JValue::Bool(dark)]
    }
    match env.call_static_method(
        VIEW, "nativeRenderHtml", "([BFFFZ)Lorg/smallthingz/blitz/EmailHtmlView$ResolvedTree;", &render_args(bytes, width, height, density, dark),
    ) {
        Ok(value) => {
            let resolved = value.l()?;
            if !resolved.is_null() {
                return Ok(resolved);
            }
        }
        Err(Error::JavaException) => {
            let caught = capture_exception(env)?;
            if !env.is_instance_of(&caught, "java/lang/UnsatisfiedLinkError")? {
                return rethrow(env, caught);
            }
        }
        Err(error) => return Err(error),
    }

    // The existing inert Java parser owns all cases declined by the direct parser.
    let parsed = env.call_static_method(
        "org/smallthingz/blitz/MailDom",
        "read",
        "(Ljava/lang/String;)Lorg/smallthingz/blitz/MailDom$Parsed;",
        &[JValue::Object(html)],
    )?.l()?;
    let wire = env.get_field(&parsed, "wire", "[B")?.l()?;
    let tree = env.call_static_method(VIEW, "nativeRender", "([BFFFZ)[B", &render_args(&wire, width, height, density, dark))?.l()?;
    let flow = env.get_field(&parsed, "paragraphFlow", "Ljava/lang/String;")?.l()?;
    env.new_object(RESOLVED, "([BLjava/lang/String;)V", &[JValue::Object(&tree), JValue::Object(&flow)])
}

fn decode_tree<'env>(
    env: &mut JNIEnv<'env>,
    tree: &JByteArray<'_>,
    canvas: jint,
    width: jint,
    flow: &JString<'_>,
) -> Result<JObject<'env>> {
    let parsed = match env.call_static_method(
        TREE, "read", "([BI)Lorg/smallthingz/blitz/ViewTree;", &[JValue::Object(tree), JValue::Int(canvas)],
    ) {
        Ok(value) => value.l()?,
        Err(Error::JavaException) => {
            let caught = capture_exception(env)?;
            if env.is_instance_of(&caught, "java/io/IOException")? {
                return throw_with_cause(env, "java/lang/IllegalStateException", "Invalid renderer output", &caught);
            }
            return rethrow(env, caught);
        }
        Err(error) => return Err(error),
    };
    env.new_object(
        DOCUMENT,
        "(Lorg/smallthingz/blitz/ViewTree;ILjava/lang/String;)V",
        &[JValue::Object(&parsed), JValue::Int(width), JValue::Object(flow)],
    )
}

fn prepare<'env>(
    env: &mut JNIEnv<'env>,
    context: &JObject<'_>,
    html: &JString<'_>,
    width: jint,
    height: jint,
    dark: jboolean,
    allow_spans: jboolean,
) -> Result<JObject<'env>> {
    if context.is_null() {
        env.throw_new("java/lang/NullPointerException", "context")?;
        return Err(Error::JavaException);
    }
    let resources = env.call_method(context, "getResources", "()Landroid/content/res/Resources;", &[])?.l()?;
    let metrics = env.call_method(&resources, "getDisplayMetrics", "()Landroid/util/DisplayMetrics;", &[])?.l()?;
    let density = env.get_field(&metrics, "density", "F")?.f()?;
    let resolved = render_tree(env, html, width, height, density, dark)?;
    let tree = JByteArray::from(env.get_field(&resolved, "tree", "[B")?.l()?);
    if allow_spans == 0 && env.get_array_length(&tree)? != 0 {
        let mut version = [0];
        env.get_byte_array_region(&tree, 0, &mut version)?;
        if version[0] == 3 {
            return budget_exception(env, "tableRowSpan");
        }
    }
    let canvas = env.call_static_method(
        "org/smallthingz/blitz/ReaderTextContrast", "readerCanvas", "(Ljava/lang/String;)I", &[JValue::Object(html)],
    )?.i()?;
    let flow = JString::from(env.get_field(&resolved, "paragraphFlow", "Ljava/lang/String;")?.l()?);
    decode_tree(env, &tree, canvas, width, &flow)
}

fn parts(env: &mut JNIEnv<'_>, document: &JObject<'_>) -> Result<jint> {
    env.get_field(document, "interactiveTableParts", "I")?.i()
}

fn windowed_table_plan<'env>(env: &mut JNIEnv<'env>, document: &JObject<'_>) -> Result<JObject<'env>> {
    let parts = parts(env, document)?;
    let root = env.get_field(document, "body", "Lorg/smallthingz/blitz/ViewTree$Element;")?.l()?;
    env.call_static_method(
        "org/smallthingz/blitz/TablePlan",
        "find",
        "(Lorg/smallthingz/blitz/ViewTree$Element;I)Lorg/smallthingz/blitz/TablePlan;",
        &[JValue::Object(&root), JValue::Int(parts)],
    )?.l()
}

fn finish<T>(env: &mut JNIEnv<'_>, result: std::thread::Result<Result<T>>, fallback: T) -> T {
    if let Ok(Ok(value)) = result {
        return value;
    }
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Unable to prepare document");
    }
    fallback
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_prepareNative(
    mut env: JNIEnv<'_>, _class: JClass<'_>, context: JObject<'_>, html: JString<'_>,
    width: jint, height: jint, dark: jboolean, allow_spans: jboolean,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| {
        prepare(&mut env, &context, &html, width, height, dark, allow_spans).map(JObject::into_raw)
    }));
    finish(&mut env, result, null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_renderTree(
    mut env: JNIEnv<'_>, _class: JClass<'_>, html: JString<'_>,
    width: jint, height: jint, density: jfloat, dark: jboolean,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| {
        render_tree(&mut env, &html, width, height, density, dark).map(JObject::into_raw)
    }));
    finish(&mut env, result, null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_decodeTree(
    mut env: JNIEnv<'_>, _class: JClass<'_>, tree: JByteArray<'_>,
    canvas: jint, width: jint, flow: JString<'_>,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| {
        decode_tree(&mut env, &tree, canvas, width, &flow).map(JObject::into_raw)
    }));
    finish(&mut env, result, null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024Document_exceedsInteractiveTableBudget(
    mut env: JNIEnv<'_>, document: JObject<'_>,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| {
        parts(&mut env, &document).map(|count| jboolean::from(count > MAX_TABLE_PARTS))
    }));
    finish(&mut env, result, 0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024Document_windowedTablePlan(
    mut env: JNIEnv<'_>, document: JObject<'_>,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| windowed_table_plan(&mut env, &document).map(JObject::into_raw)));
    finish(&mut env, result, null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024Document_requireInteractiveTableBudget(
    mut env: JNIEnv<'_>, document: JObject<'_>,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if parts(&mut env, &document)? > MAX_TABLE_PARTS {
            budget_exception(&mut env, "tableBudgetExceeded")
        } else {
            Ok(())
        }
    }));
    finish(&mut env, result, ());
}
