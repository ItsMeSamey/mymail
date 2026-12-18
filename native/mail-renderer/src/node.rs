use std::cell::Cell;
use std::fmt;
use std::ops::Range;
use std::ptr::NonNull;

use markup5ever::{LocalName, local_name, tendril::StrTendril};
use selectors::matching::ElementSelectorFlags;
use style::dom::OpaqueNode;
use style::properties::PropertyDeclarationBlock;
use style::servo_arc::Arc;
use style::shared_lock::{Locked, SharedRwLock};

use crate::stylo_data::StyloData;

// The host sends nodes in preorder and bounds the document before insertion.
const NONE: u16 = u16::MAX;
const _: () = assert!(crate::MAX_ELEMENTS < NONE as usize);

#[derive(Debug, Clone, Copy)]
pub(crate) enum NodeData {
    Document,
    Element(u16),
    Text(u16),
}

#[derive(Debug)]
pub(crate) struct Attribute {
    pub name: LocalName,
    pub value: StrTendril,
}

#[derive(Debug)]
pub(crate) struct ElementData {
    pub name: LocalName,
    pub attrs: Range<u32>,
    pub id: Option<style::Atom>,
    pub classes: Range<u32>,
    pub legacy_style: Option<Arc<Locked<PropertyDeclarationBlock>>>,
    pub style_attribute: Option<Arc<Locked<PropertyDeclarationBlock>>>,
    pub linked: bool,
    pub stylo: StyloData,
}

impl ElementData {
    pub fn new(name: LocalName, attrs: Range<u32>) -> Self {
        Self {
            name,
            attrs,
            id: None,
            classes: 0..0,
            legacy_style: None,
            style_attribute: None,
            linked: false,
            stylo: StyloData::default(),
        }
    }
}

pub(crate) struct Entry {
    pub id: u16,
    owner: Cell<Option<NonNull<Tree>>>,
    pub data: NodeData,
    parent: u16,
    previous: u16,
    last_child: u16,
    end: u16,
    pub flags: Cell<ElementSelectorFlags>,
}

pub(crate) struct Tree {
    pub entries: Vec<Entry>,
    pub elements: Vec<ElementData>,
    pub attrs: Vec<Attribute>,
    pub text: String,
    pub text_offsets: Vec<u32>,
    pub classes: Vec<style::Atom>,
    pub lock: SharedRwLock,
    pub has_rowspans: bool,
    pub quirks: style::context::QuirksMode,
}

impl Tree {
    pub fn new() -> Self {
        let mut tree = Self {
            entries: Vec::new(),
            elements: Vec::new(),
            attrs: Vec::new(),
            text: String::new(),
            text_offsets: vec![0],
            classes: Vec::new(),
            lock: SharedRwLock::new(),
            has_rowspans: false,
            quirks: style::context::QuirksMode::NoQuirks,
        };
        tree.create(NodeData::Document, NONE);
        tree
    }

    pub fn create(&mut self, data: NodeData, parent: u16) -> u16 {
        let id = self.entries.len() as u16;
        let previous = if parent == NONE {
            NONE
        } else {
            std::mem::replace(&mut self.entries[usize::from(parent)].last_child, id)
        };
        self.entries.push(Entry {
            id,
            data,
            parent,
            previous,
            last_child: NONE,
            end: id + 1,
            owner: Cell::new(None),
            flags: Cell::new(ElementSelectorFlags::empty()),
        });
        id
    }

    // Most extended documents have a newsletter, footer, or outer layout
    // around the table. Establish this cheap structural exclusion before CSS.
    pub fn has_standalone_table(&self) -> bool {
        let mut tables = self
            .elements
            .iter()
            .filter(|el| el.name == local_name!("table"));
        if tables.next().is_none() || tables.next().is_some() {
            return false;
        }
        let Some(body) = self.entries.iter().find(|e| {
            matches!(e.data, NodeData::Element(i)
            if self.elements[usize::from(i)].name == local_name!("body"))
        }) else {
            return false;
        };
        let children = Children {
            entries: &self.entries,
            next: body.id + 1,
            end: body.end,
        };
        let mut found = false;
        for child in children {
            if let NodeData::Element(i) = child.data {
                if self.elements[usize::from(i)].name != local_name!("table") {
                    return false;
                }
                found = true;
            }
        }
        found
    }

    // Only direct, fixed-content image boxes need HTML block alignment. Other
    // element children can become CSS tables and must retain the existing text
    // inheritance across those tables. Direct text siblings are harmless.
    pub fn has_only_image_elements(&self, parent: &Entry) -> bool {
        let mut has_image = false;
        let children = Children { entries: &self.entries, next: parent.id + 1, end: parent.end };
        for child in children {
            if let NodeData::Element(index) = child.data {
                if self.elements[usize::from(index)].name != local_name!("img") {
                    return false;
                }
                has_image = true;
            }
        }
        has_image
    }

    pub fn close(&mut self, id: u16) {
        self.entries[usize::from(id)].end = self.entries.len() as u16;
    }

    pub fn freeze(self) -> FrozenTree {
        let tree = Box::new(self);
        let owner = NonNull::from(tree.as_ref());
        for entry in &tree.entries {
            entry.owner.set(Some(owner));
        }
        FrozenTree(tree)
    }
}

/// Owns the stable, immutable tree borrowed by a Stylo traversal.
pub(crate) struct FrozenTree(Box<Tree>);

impl FrozenTree {
    pub fn lock(&self) -> &SharedRwLock {
        &self.0.lock
    }

    pub fn root(&self) -> Node<'_> {
        Node(&self.0.entries[0])
    }

    pub fn body(&self) -> Option<Node<'_>> {
        self.root()
            .first_element_child()?
            .dom_children()
            .find(|node| node.is_element_with_tag_name(&local_name!("body")))
    }
}

// Stylo's sharing cache requires a pointer-sized element handle.
#[derive(Clone, Copy)]
pub(crate) struct Node<'a>(&'a Entry);

impl PartialEq for Node<'_> {
    fn eq(&self, other: &Self) -> bool {
        std::ptr::eq(self.0, other.0)
    }
}
impl Eq for Node<'_> {}

impl fmt::Debug for Node<'_> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_tuple("Node").field(&self.id).finish()
    }
}

impl std::ops::Deref for Node<'_> {
    type Target = Entry;
    fn deref(&self) -> &Entry {
        self.0
    }
}

impl<'a> Node<'a> {
    fn tree(&self) -> &'a Tree {
        let owner = self.0.owner.get().expect("nodes only exist after freeze");
        // FrozenTree sets this pointer after allocation and only lends shared
        // handles. The entry is a borrow of that allocation's owned arena.
        unsafe { owner.as_ref() }
    }

    pub fn with(&self, id: u16) -> Self {
        Self(&self.tree().entries[usize::from(id)])
    }
    pub fn document_quirks(&self) -> style::context::QuirksMode {
        self.tree().quirks
    }
    pub fn guard(&self) -> &'a SharedRwLock {
        &self.tree().lock
    }
    pub fn owner_doc(&self) -> Self {
        self.with(0)
    }
    pub fn opaque(&self) -> OpaqueNode {
        OpaqueNode(self.0 as *const Entry as usize)
    }
    pub fn entry(&self) -> &'a Entry {
        self.0
    }
    pub fn parent_node(&self) -> Option<Self> {
        (self.parent != NONE).then(|| self.with(self.parent))
    }
    pub fn subtree(&self) -> impl Iterator<Item = Self> + 'a {
        self.tree().entries[usize::from(self.id)..usize::from(self.end)]
            .iter()
            .map(Self)
    }
    pub fn dom_children(&self) -> Children<'a> {
        Children {
            entries: &self.tree().entries,
            next: self.id + 1,
            end: self.end,
        }
    }
    pub fn last_child_node(&self) -> Option<Self> {
        (self.last_child != NONE).then(|| self.with(self.last_child))
    }
    pub fn first_element_child(&self) -> Option<Self> {
        self.dom_children().find(Self::is_element)
    }
    pub fn previous_node(&self) -> Option<Self> {
        (self.previous != NONE).then(|| self.with(self.previous))
    }
    pub fn next_node(&self) -> Option<Self> {
        (self.end < self.parent_node()?.end).then(|| self.with(self.end))
    }
    pub fn is_element(&self) -> bool {
        matches!(self.data, NodeData::Element(_))
    }
    pub fn is_text_node(&self) -> bool {
        matches!(self.data, NodeData::Text(_))
    }
    pub fn element_data(&self) -> Option<&'a ElementData> {
        match self.data {
            NodeData::Element(index) => Some(&self.tree().elements[usize::from(index)]),
            _ => None,
        }
    }
    pub fn text(&self) -> Option<&'a str> {
        match self.data {
            NodeData::Text(index) => {
                let tree = self.tree();
                let i = usize::from(index);
                Some(&tree.text[tree.text_offsets[i] as usize..tree.text_offsets[i + 1] as usize])
            }
            _ => None,
        }
    }
    pub fn is_element_with_tag_name(&self, tag: &LocalName) -> bool {
        self.element_data().is_some_and(|el| el.name == *tag)
    }
    pub fn classes(&self) -> &'a [style::Atom] {
        let Some(el) = self.element_data() else {
            return &[];
        };
        &self.tree().classes[el.classes.start as usize..el.classes.end as usize]
    }
    pub fn attrs(&self) -> Option<&'a [Attribute]> {
        let range = &self.element_data()?.attrs;
        Some(&self.tree().attrs[range.start as usize..range.end as usize])
    }
    pub fn attr(&self, name: &str) -> Option<&'a str> {
        self.attrs()?
            .iter()
            .find(|a| &*a.name == name)
            .map(|a| a.value.as_ref())
    }
    pub fn selector_flags(&self) -> &'a Cell<ElementSelectorFlags> {
        &self.entry().flags
    }
    pub fn try_stylo_element_data(&self) -> Option<&'a StyloData> {
        self.element_data().map(|el| &el.stylo)
    }
    pub fn stylo_element_data(&self) -> &'a StyloData {
        self.try_stylo_element_data().expect("element")
    }
}

// Keep the compact headers bounded on arm64 and the 64-bit host used for tests.
#[cfg(target_pointer_width = "64")]
const _: () = {
    assert!(size_of::<Entry>() <= 32);
    assert!(size_of::<ElementData>() <= 96);
};

pub(crate) struct Children<'a> {
    entries: &'a [Entry],
    next: u16,
    end: u16,
}

impl<'a> Iterator for Children<'a> {
    type Item = Node<'a>;

    fn next(&mut self) -> Option<Self::Item> {
        if self.next >= self.end {
            return None;
        }
        let entry = &self.entries[usize::from(self.next)];
        self.next = entry.end;
        Some(Node(entry))
    }
}
