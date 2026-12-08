//! Navigation uses the active message's position in the published page.
use crate::App;

#[derive(Clone, Copy)]
pub(crate) enum Step { Previous, Next }

impl Step {
    pub(crate) fn letter(value: u32) -> Option<Self> {
        match char::from_u32(value)? {
            'j' | 'p' => Some(Self::Previous),
            'n' | 'k' => Some(Self::Next),
            _ => None,
        }
    }
}

impl App {
    pub(crate) fn adjacent_row(&self, step: Step) -> Option<usize> {
        let id = self.reader_header_key()?.id;
        let current = self.messages.iter().position(|row| row.0 == id)?;
        let offset = match step { Step::Previous => -1, Step::Next => 1 };
        let next = current.checked_add_signed(offset)?;
        (next < self.messages.len()).then_some(next)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    #[test]
    fn adjacency_stays_on_the_published_page_and_requires_the_open_row() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<608)
            INSERT INTO messages(id,folder_id,subject,deleted,empty,date) SELECT x,1,'row',0,0,x FROM n;");
        let mut app = App::open(&f.path());
        assert!(app.adjacent_row(Step::Next).is_none());
        let first = app.messages[0].0;
        let last = app.messages.last().unwrap().0;
        app.begin_reader(first).unwrap();
        assert_eq!(app.adjacent_row(Step::Previous), None);
        assert_eq!(app.adjacent_row(Step::Next), Some(1));
        app.begin_reader(last).unwrap();
        assert!(app.has_older());
        assert_eq!(app.adjacent_row(Step::Next), None);
        assert_eq!(app.adjacent_row(Step::Previous), Some(app.messages.len() - 2));
        app.messages.pop();
        assert_eq!(app.adjacent_row(Step::Previous), None);
        assert_eq!(app.adjacent_row(Step::Next), None);
    }
}
