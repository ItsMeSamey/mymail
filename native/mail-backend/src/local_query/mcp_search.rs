//! Local read-only MCP search policy. Only fixed SQL and the ordered kinds
//! of bound values leave Rust. Account/folder proof, user text, selected
//! values, statement execution and row mapping stay with the platform.
use alloc::string::String;

const FOLDER: usize = 1;
const BEFORE: usize = 2;
const TEXT: usize = 4;
const SCOPE_COUNT: usize = 8;
const ORDER_PREFIX: &str = "messages.id DESC LIMIT ";
const MIN_PAGE: &str = "1";
const MAX_PAGE: &str = "50";
const MAX_QUERY_BYTES: &str = "512";
const LOOKAHEAD: &str = "1";
// First unit is escape, second wildcard, and all units in this vocabulary
// are escaped in literal input. Do not make this a heuristic over SQL text.
const LIKE_META: &str = r"\%_";

const SUBJECT_TERMS: &str = r"(subject LIKE ? ESCAPE '\' OR sender_list LIKE ? ESCAPE '\' OR to_list LIKE ? ESCAPE '\' OR preview LIKE ? ESCAPE '\')";

fn scope(mask: usize) -> (String, String) {
    let mut where_sql = String::from("1 = 1");
    let mut binding = String::new();
    if mask & FOLDER != 0 {
        where_sql.push_str(" AND messages.folder_id = ?");
        binding.push('F');
    }
    if mask & BEFORE != 0 {
        where_sql.push_str(" AND messages.id < ?");
        binding.push('B');
    }
    if mask & TEXT != 0 {
        where_sql.push_str(" AND ");
        where_sql.push_str(SUBJECT_TERMS);
        binding.push_str("TTTT");
    }
    (where_sql, binding)
}

pub fn mcp_search_plan() -> [String; 22] {
    let mut out = core::array::from_fn(|_| String::new());
    for mask in 0..SCOPE_COUNT {
        let (where_sql, binding) = scope(mask);
        out[mask] = where_sql;
        out[SCOPE_COUNT + mask] = binding;
    }
    for (i, fixed) in [ORDER_PREFIX, MIN_PAGE, MAX_PAGE, MAX_QUERY_BYTES, LOOKAHEAD, LIKE_META].into_iter().enumerate() {
        out[2 * SCOPE_COUNT + i] = String::from(fixed);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_sql_bind_order_and_case_remain_fixed_for_all_scopes() {
        let plan = mcp_search_plan();
        for (i, bind) in ["", "F", "B", "FB", "TTTT", "FTTTT", "BTTTT", "FBTTTT"].into_iter().enumerate() {
            assert_eq!(plan[8 + i], bind);
            assert_eq!(plan[i].matches('?').count(), bind.len());
            assert_eq!(plan[i].matches(r"ESCAPE '\'").count(), if i & TEXT != 0 { 4 } else { 0 });
        }
        assert_eq!(plan[0], "1 = 1");
        assert_eq!(plan[3], "1 = 1 AND messages.folder_id = ? AND messages.id < ?");
        assert_eq!(&plan[16..], ["messages.id DESC LIMIT ", "1", "50", "512", "1", r"\%_"]);
    }
}
