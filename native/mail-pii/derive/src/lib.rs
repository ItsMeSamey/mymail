//! Derive fail-closed diagnostic formatting for Rust data types.

use proc_macro::TokenStream;
use proc_macro2::TokenStream as Tokens;
use quote::{format_ident, quote, quote_spanned, ToTokens};
use std::collections::BTreeSet;
use syn::{
    parse_macro_input, parse_quote, spanned::Spanned, visit::{self, Visit},
    Attribute, Data, DeriveInput, Error, ExprPath, Fields, GenericParam, Generics, Ident, Index, Member, Result, Type, TypePath,
};

#[proc_macro_derive(PiiSafe, attributes(pii))]
pub fn derive_pii_safe(input: TokenStream) -> TokenStream {
    expand(parse_macro_input!(input as DeriveInput))
        .unwrap_or_else(Error::into_compile_error)
        .into()
}

#[derive(Clone, Copy, Default, Eq, PartialEq)]
enum Policy {
    #[default]
    Plain,
    Nested,
    Hide,
    Mask,
}

fn class_marker(attrs: &[Attribute]) -> Result<bool> {
    let mut marked = false;
    for attr in attrs.iter().filter(|attr| attr.path().is_ident("pii")) {
        attr.parse_nested_meta(|meta| {
            if !meta.path.is_ident("has_pii") {
                return Err(meta.error("expected #[pii(has_pii)] on a type"));
            }
            if marked { return Err(meta.error("duplicate has_pii marker")); }
            marked = true;
            Ok(())
        })?;
    }
    Ok(marked)
}

fn field_policy(attrs: &[Attribute]) -> Result<Policy> {
    let (mut mask, mut hide, mut nested) = (false, false, false);
    for attr in attrs.iter().filter(|attr| attr.path().is_ident("pii")) {
        attr.parse_nested_meta(|meta| {
            if meta.path.is_ident("mask") { mask = true; }
            else if meta.path.is_ident("hide") { hide = true; }
            else if meta.path.is_ident("nested") { nested = true; }
            else { return Err(meta.error("expected mask, hide, or nested on a field")); }
            Ok(())
        })?;
    }
    if mask { Ok(Policy::Mask) }
    else if hide { Ok(Policy::Hide) }
    else if nested { Ok(Policy::Nested) }
    else { Ok(Policy::Plain) }
}

struct Shape<'a> {
    owner: &'a Ident,
    parameters: &'a BTreeSet<String>,
    recursive: bool,
    generic: bool,
}

impl<'ast> Visit<'ast> for Shape<'_> {
    fn visit_type_path(&mut self, ty: &'ast TypePath) {
        if let Some(first) = ty.path.segments.first() {
            self.generic |= self.parameters.contains(&first.ident.to_string());
        }
        if ty.qself.is_none() && ty.path.leading_colon.is_none() {
            let mut segments = ty.path.segments.iter();
            self.recursive |= match (segments.next(), segments.next(), segments.next()) {
                (Some(first), None, None) => first.ident == "Self" || first.ident == *self.owner,
                (Some(first), Some(second), None) => first.ident == "self" && second.ident == *self.owner,
                _ => false,
            };
        }
        visit::visit_type_path(self, ty);
    }

    fn visit_expr_path(&mut self, expr: &'ast ExprPath) {
        if let Some(first) = expr.path.segments.first() {
            self.generic |= self.parameters.contains(&first.ident.to_string());
        }
        visit::visit_expr_path(self, expr);
    }
}

fn shape(ty: &Type, owner: &Ident, parameters: &BTreeSet<String>) -> (bool, bool) {
    let mut shape = Shape { owner, parameters, recursive: false, generic: false };
    shape.visit_type(ty);
    (shape.recursive, shape.generic)
}

struct Bounds<'a> {
    owner: &'a Ident,
    parameters: BTreeSet<String>,
    seen: BTreeSet<String>,
    generics: Generics,
}

impl<'ast> Visit<'ast> for Bounds<'_> {
    fn visit_type(&mut self, ty: &'ast Type) {
        let (recursive, generic) = shape(ty, self.owner, &self.parameters);
        if !generic { return; }
        if recursive {
            // Do not demand a self-referential where predicate. Visit only its
            // generic argument subtrees so e.g. Result<Box<Self>, T> bounds T.
            visit::visit_type(self, ty);
        } else if self.seen.insert(ty.to_token_stream().to_string()) {
            self.generics.make_where_clause().predicates.push(parse_quote!(#ty: ::mail_pii::PiiSafeValue));
        }
    }
}

struct Field<'a> {
    ty: &'a Type,
    policy: Policy,
    name: String,
    member: Member,
    binding: Ident,
}

fn bare(name: &Ident) -> String {
    let name = name.to_string();
    name.strip_prefix("r#").unwrap_or(&name).to_owned()
}

fn fields(fields: &Fields) -> Result<Vec<Field<'_>>> {
    fields.iter().enumerate().map(|(index, field)| {
        let member = field.ident.clone().map_or_else(|| Member::Unnamed(Index::from(index)), Member::Named);
        Ok(Field {
            ty: &field.ty,
            policy: field_policy(&field.attrs)?,
            name: field.ident.as_ref().map_or_else(|| index.to_string(), bare),
            member,
            binding: format_ident!("__mail_pii_field_{index}"),
        })
    }).collect()
}

fn renders(name: &str, fields: &[Field<'_>], enum_fields: bool, formatter: &Ident) -> Tokens {
    let mut pieces = Vec::new();
    let mut visible = 0;
    let mut hidden = 0;
    let start = format!("{name}(");
    for field in fields {
        if field.policy == Policy::Hide {
            hidden += 1;
            continue;
        }
        let prefix = format!("{}{} = ", if visible == 0 { "" } else { ", " }, field.name);
        visible += 1;
        let Field { member, binding, .. } = field;
        let rendered = if field.policy == Policy::Mask {
            quote!(#formatter.write_str(::mail_pii::MASKED)?;)
        } else {
            let accessor = if enum_fields { quote!(#binding) } else { quote!(&self.#member) };
            quote_spanned!(field.ty.span()=> ::mail_pii::PiiSafeValue::fmt_pii(#accessor, #formatter)?;)
        };
        pieces.push(quote!(#formatter.write_str(#prefix)?; #rendered));
    }
    if hidden > 0 {
        let suffix = format!("{}+{hidden} hidden properties", if visible == 0 { "" } else { ", " });
        pieces.push(quote!(#formatter.write_str(#suffix)?;));
    }
    quote! {
        #formatter.write_str(#start)?;
        #(#pieces)*
        #formatter.write_str(")")
    }
}

fn enum_pattern(fields: &Fields, layout: &[Field<'_>]) -> Tokens {
    let entries = layout.iter().map(|field| {
        let Field { member, binding, policy, .. } = field;
        let binding = if matches!(policy, Policy::Hide | Policy::Mask) { quote!(_) } else { quote!(#binding) };
        match fields {
            Fields::Named(_) => quote!(#member: #binding),
            _ => binding,
        }
    });
    match fields {
        Fields::Named(_) => quote!({ #(#entries),* }),
        Fields::Unnamed(_) => quote!(( #(#entries),* )),
        Fields::Unit => quote!(),
    }
}

fn expand(input: DeriveInput) -> Result<Tokens> {
    let marked = class_marker(&input.attrs)?;
    let owner = &input.ident;
    let owner_name = bare(owner);
    let formatter = format_ident!("__mail_pii_formatter");
    let mut layouts = Vec::new();
    let body = match &input.data {
        Data::Struct(data) => {
            layouts.push(fields(&data.fields)?);
            renders(&owner_name, &layouts[0], false, &formatter)
        }
        Data::Enum(data) => {
            if data.variants.is_empty() {
                quote!(match *self {})
            } else {
                let mut arms = Vec::new();
                for variant in &data.variants {
                    if let Some(attr) = variant.attrs.iter().find(|attr| attr.path().is_ident("pii")) {
                        return Err(Error::new_spanned(attr, "put pii annotations on the enum or its fields"));
                    }
                    layouts.push(fields(&variant.fields)?);
                    let layout = layouts.last().unwrap();
                    let ident = &variant.ident;
                    let name = format!("{owner_name}::{}", bare(ident));
                    let pattern = enum_pattern(&variant.fields, layout);
                    let rendered = renders(&name, layout, true, &formatter);
                    arms.push(quote!(Self::#ident #pattern => { #rendered }));
                }
                quote!(match self { #(#arms),* })
            }
        }
        Data::Union(_) => return Err(Error::new_spanned(owner, "PiiSafe cannot derive for a union")),
    };

    let mut bounds = Bounds {
        owner,
        parameters: input.generics.params.iter().filter_map(|param| match param {
            GenericParam::Type(param) => Some(param.ident.to_string()),
            GenericParam::Const(param) => Some(param.ident.to_string()),
            GenericParam::Lifetime(_) => None,
        }).collect(),
        seen: BTreeSet::new(),
        generics: input.generics.clone(),
    };
    let mut contains_redaction = false;
    let mut nested_checks = Vec::new();
    let mut sensitive = Vec::new();
    let mut checks = Vec::new();
    for field in layouts.iter().flatten() {
        let ty = field.ty;
        match field.policy {
            Policy::Hide | Policy::Mask => {
                if !marked {
                    return Err(Error::new(ty.span(), "masked or hidden fields require #[pii(has_pii)] on the type"));
                }
                contains_redaction = true;
            }
            Policy::Nested | Policy::Plain => {
                bounds.visit_type(ty);
                let is_sensitive = quote_spanned!(ty.span()=> <#ty as ::mail_pii::PiiSafeValue>::HAS_PII);
                if !marked {
                    if field.policy == Policy::Nested {
                        return Err(Error::new(ty.span(), "nested pii fields require #[pii(has_pii)] on the type"));
                    }
                    checks.push(quote_spanned!(ty.span()=>
                        ::core::assert!(!#is_sensitive, "sensitive field escapes type without #[pii(has_pii)]");
                    ));
                }
                if field.policy == Policy::Nested {
                    nested_checks.push(quote_spanned!(ty.span()=>
                        ::core::assert!(#is_sensitive, "#[pii(nested)] requires a sensitive field type");
                    ));
                }
                // A type's own marker is not independent evidence that it
                // contains PII. Explicit nested fields may otherwise prove
                // sensitivity through audited containers, unlike plain fields.
                if !shape(ty, owner, &bounds.parameters).0 {
                    sensitive.push(if field.policy == Policy::Nested {
                        is_sensitive
                    } else {
                        quote_spanned!(ty.span()=> <#ty as ::mail_pii::PiiSafeValue>::MARKED)
                    });
                }
            }
        }
    }
    if marked && !contains_redaction {
        if sensitive.is_empty() {
            return Err(Error::new_spanned(owner, "#[pii(has_pii)] requires a sensitive field"));
        }
        checks.push(quote! {
            ::core::assert!(false #(|| #sensitive)*, "#[pii(has_pii)] requires a masked, hidden, or sensitive field");
        });
    }
    checks.extend(nested_checks);

    let (impl_generics, ty_generics, where_clause) = bounds.generics.split_for_impl();
    let trait_marker = marked.then(|| {
        quote!(impl #impl_generics ::mail_pii::HasPii for #owner #ty_generics #where_clause {})
    });
    // With concrete fields, force checks even if the type is never formatted.
    // Stable Rust cannot validate every arbitrary generic instantiation at its
    // definition; the same associated const is forced when formatting each one.
    let eager = if input.generics.params.is_empty() {
        quote!(let () = <#owner as __MailPiiDeriveCheck>::CHECK;)
    } else if bounds.parameters.is_empty() {
        // Lifetimes cannot change type-level sensitivity.
        let lifetimes = input.generics.lifetimes().map(|_| quote!('static));
        quote!(let () = <#owner<#(#lifetimes),*> as __MailPiiDeriveCheck>::CHECK;)
    } else {
        quote!()
    };
    Ok(quote! {
        const _: () = {
            trait __MailPiiDeriveCheck { const CHECK: (); }
            impl #impl_generics __MailPiiDeriveCheck for #owner #ty_generics #where_clause {
                const CHECK: () = { #(#checks)* };
            }
            #eager

            impl #impl_generics ::mail_pii::PiiSafeValue for #owner #ty_generics #where_clause {
                const HAS_PII: bool = #marked;
                const MARKED: bool = #marked;
                fn fmt_pii(&self, #formatter: &mut ::core::fmt::Formatter<'_>) -> ::core::fmt::Result {
                    let () = const { <Self as __MailPiiDeriveCheck>::CHECK };
                    #body
                }
            }

            impl #impl_generics ::core::fmt::Debug for #owner #ty_generics #where_clause {
                fn fmt(&self, #formatter: &mut ::core::fmt::Formatter<'_>) -> ::core::fmt::Result {
                    ::mail_pii::PiiSafeValue::fmt_pii(self, #formatter)
                }
            }

            impl #impl_generics ::core::fmt::Display for #owner #ty_generics #where_clause {
                fn fmt(&self, #formatter: &mut ::core::fmt::Formatter<'_>) -> ::core::fmt::Result {
                    ::mail_pii::PiiSafeValue::fmt_pii(self, #formatter)
                }
            }

            #trait_marker
        };
    })
}
