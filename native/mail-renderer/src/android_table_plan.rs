//! Eligibility and representative selection for bounded windowed Android tables.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JClass, JIntArray, JObject, JObjectArray, JValue};
use jni::sys::{JNI_FALSE, JNI_TRUE, jboolean, jint, jobject};

const ELEMENT: &str = "org/smallthingz/blitz/ViewTree$Element";
const PLAN: &str = "org/smallthingz/blitz/TablePlan";
const TABLE: i8 = 6;
const GROUP: i8 = 7;
const ROW: i8 = 8;
const CELL: i8 = 9;
const MIN_ROWS: jint = 100;
const MAX_ROWS: jint = 512;
const MAX_COLUMNS: jint = 8;
const MAX_OUTSIDE_NODES: jint = 192;

fn children<'env>(env: &mut JNIEnv<'env>, node: &JObject<'_>) -> Result<JObjectArray<'env>> {
    Ok(env
        .get_field(node, "children", "[Ljava/lang/Object;")?
        .l()?
        .into())
}

fn kind(env: &mut JNIEnv<'_>, node: &JObject<'_>) -> Result<i8> {
    env.get_field(node, "kind", "B")?.b()
}

fn dimensions(env: &mut JNIEnv<'_>, node: &JObject<'_>) -> Result<(f32, f32)> {
    let style = env.get_field(node, "style", "Lorg/smallthingz/blitz/ViewTree$Style;")?.l()?;
    let style = env.auto_local(style);
    Ok((
        env.get_field(&*style, "width", "F")?.f()?,
        env.get_field(&*style, "height", "F")?.f()?,
    ))
}

#[derive(Default)]
struct Grid {
    rows: jint,
    columns: jint,
}

fn collect(
    env: &mut JNIEnv<'_>,
    element: &JClass<'_>,
    node: &JObject<'_>,
    rows: &JObject<'_>,
    grid: &mut Grid,
) -> Result<bool> {
    let items = children(env, node)?;
    let items = env.auto_local(items);
    for i in 0..env.get_array_length(&*items)? {
        let item = env.get_object_array_element(&*items, i)?;
        let item = env.auto_local(item);
        if !env.is_instance_of(&*item, element)? {
            continue;
        }
        match kind(env, &*item)? {
            GROUP if collect(env, element, &*item, rows, grid)? => {}
            ROW if grid.rows < MAX_ROWS && dimensions(env, &*item)?.1.is_nan() => {
                let cells = children(env, &*item)?;
                let cells = env.auto_local(cells);
                let columns = env.get_array_length(&*cells)?;
                if !(1..=MAX_COLUMNS).contains(&columns)
                    || (grid.rows != 0 && grid.columns != columns)
                {
                    return Ok(false);
                }
                for j in 0..columns {
                    let cell = env.get_object_array_element(&*cells, j)?;
                    let cell = env.auto_local(cell);
                    if !env.is_instance_of(&*cell, element)?
                        || kind(env, &*cell)? != CELL
                        || env.get_field(&*cell, "colspan", "B")?.b()? != 1
                    {
                        return Ok(false);
                    }
                    let (width, height) = dimensions(env, &*cell)?;
                    if !width.is_nan() || !height.is_nan() {
                        return Ok(false);
                    }
                }
                env.call_method(rows, "add", "(Ljava/lang/Object;)Z", &[JValue::Object(&*item)])?;
                grid.rows += 1;
                grid.columns = columns;
            }
            _ => return Ok(false),
        }
    }
    Ok(true)
}

fn find_table<'env>(
    env: &mut JNIEnv<'env>,
    element: &JClass<'_>,
    node: &JObject<'_>,
    parts: jint,
) -> Result<JObject<'env>> {
    if kind(env, node)? == TABLE {
        let (width, height) = dimensions(env, node)?;
        if width == -1.0 && height.is_nan() {
            let rows = env.new_object("java/util/ArrayList", "()V", &[])?;
            let rows = env.auto_local(rows);
            let mut grid = Grid::default();
            if collect(env, element, node, &*rows, &mut grid)?
                && grid.rows >= MIN_ROWS
                && parts.wrapping_sub(grid.rows * (1 + grid.columns)) <= 100
            {
                return env.new_object(
                    PLAN,
                    "(Lorg/smallthingz/blitz/ViewTree$Element;Ljava/util/List;)V",
                    &[JValue::Object(node), JValue::Object(&*rows)],
                );
            }
        }
    }
    let items = children(env, node)?;
    let items = env.auto_local(items);
    for i in 0..env.get_array_length(&*items)? {
        let child = env.get_object_array_element(&*items, i)?;
        let child = env.auto_local(child);
        if env.is_instance_of(&*child, element)? {
            let plan = find_table(env, element, &*child, parts)?;
            if !plan.is_null() {
                return Ok(plan);
            }
        }
    }
    Ok(JObject::null())
}

fn outside(
    env: &mut JNIEnv<'_>,
    element: &JClass<'_>,
    node: &JObject<'_>,
    table: &JObject<'_>,
    left: &mut jint,
) -> Result<bool> {
    if env.is_same_object(node, table)? {
        return Ok(true);
    }
    *left -= 1;
    if *left < 0 {
        return Ok(false);
    }
    let items = children(env, node)?;
    let items = env.auto_local(items);
    for i in 0..env.get_array_length(&*items)? {
        let child = env.get_object_array_element(&*items, i)?;
        let child = env.auto_local(child);
        if env.is_instance_of(&*child, element)? {
            if !outside(env, element, &*child, table, left)? {
                return Ok(false);
            }
        } else {
            *left -= 1;
            if *left < 0 {
                return Ok(false);
            }
        }
    }
    Ok(true)
}

fn find<'env>(env: &mut JNIEnv<'env>, root: &JObject<'_>, parts: jint) -> Result<JObject<'env>> {
    if root.is_null() {
        return Ok(JObject::null());
    }
    let element = env.find_class(ELEMENT)?;
    let plan = find_table(env, &element, root, parts)?;
    if plan.is_null() {
        return Ok(plan);
    }
    let table = env.get_field(&plan, "table", "Lorg/smallthingz/blitz/ViewTree$Element;")?.l()?;
    let mut left = MAX_OUTSIDE_NODES;
    if !outside(env, &element, root, &table, &mut left)? {
        return Ok(JObject::null());
    }
    Ok(plan)
}

fn classify(env: &mut JNIEnv<'_>, plan: &JObject<'_>, metrics: &JObject<'_>) -> Result<bool> {
    let rows = env.get_field(plan, "rows", "Ljava/util/List;")?.l()?;
    let classes = JIntArray::from(
        env.call_method(
            metrics,
            "classify",
            "(Ljava/util/List;)[I",
            &[JValue::Object(&rows)],
        )?
        .l()?,
    );
    env.set_field(plan, "classes", "[I", JValue::Object(&classes))?;
    if classes.is_null() {
        return Ok(false);
    }
    let representatives = env.get_field(plan, "representatives", "Ljava/util/List;")?.l()?;
    let mut count = env.call_method(&representatives, "size", "()I", &[])?.i()?;
    let mut ids = vec![0; env.get_array_length(&classes)? as usize];
    env.get_int_array_region(&classes, 0, &mut ids)?;
    for (index, id) in ids.into_iter().enumerate() {
        if id == count {
            let row = env
                .call_method(
                    &rows,
                    "get",
                    "(I)Ljava/lang/Object;",
                    &[JValue::Int(index as jint)],
                )?
                .l()?;
            let row = env.auto_local(row);
            env.call_method(&representatives, "add", "(Ljava/lang/Object;)Z", &[JValue::Object(&*row)])?;
            count += 1;
        }
    }
    Ok(true)
}

fn report_error(env: &mut JNIEnv<'_>) {
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Unable to prepare windowed table");
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TablePlan_find(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    root: JObject<'_>,
    parts: jint,
) -> jobject {
    match catch_unwind(AssertUnwindSafe(|| find(&mut env, &root, parts))) {
        Ok(Ok(plan)) => plan.into_raw(),
        Ok(Err(_)) | Err(_) => {
            report_error(&mut env);
            null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TablePlan_classify(
    mut env: JNIEnv<'_>,
    plan: JObject<'_>,
    metrics: JObject<'_>,
) -> jboolean {
    match catch_unwind(AssertUnwindSafe(|| classify(&mut env, &plan, &metrics))) {
        Ok(Ok(true)) => JNI_TRUE,
        Ok(Ok(false)) => JNI_FALSE,
        Ok(Err(_)) | Err(_) => {
            report_error(&mut env);
            JNI_FALSE
        }
    }
}
