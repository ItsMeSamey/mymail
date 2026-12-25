//! Event construction over bounded streaming readers; storage remains factory-owned.
use alloc::vec::Vec;
use super::{*, input::{Buffered, Eol, Failure, SpanRead}, boundary::Boundary};

fn failure<R, F>(error: Failure<R>) -> Error<R, F> {
    match error { Failure::Source(e) => Error::Read(e), Failure::InvalidReadCount => Error::InvalidReadCount,
        Failure::Resource => Error::Resource }
}

pub fn parse<R: Read + ?Sized, F: BodyFactory>(source: &mut R, factory: &mut F, config: Config)
    -> Result<Message<F::Body>, Error<R::Error, F::Error>>
{
    let mut buffered = Buffered::new(source).map_err(failure)?;
    factory.begin_message().map_err(Error::Factory)?;
    let mut state = State { factory, parts: Vec::new(), config, bytes: config.max_header_bytes,
        fields: config.max_fields, framing_complete: true };
    let result = if config.normalize_eol {
        state.entity(&mut Eol::new(&mut buffered), None, "text/plain", 0)
    } else { state.entity(&mut buffered, None, "text/plain", 0) };
    match result {
        Ok(_) => match state.factory.commit_message() {
            Ok(()) => Ok(Message { parts: state.parts, framing_complete: state.framing_complete }),
            Err(error) => { state.factory.abort_message(); Err(Error::Factory(error)) }
        },
        Err(error) => { state.factory.abort_message(); Err(error) }
    }
}

struct State<'a, F: BodyFactory> {
    factory: &'a mut F, parts: Vec<Part<F::Body>>, config: Config,
    bytes: usize, fields: usize, framing_complete: bool,
}
impl<F: BodyFactory> State<'_, F> {
    fn copy<R>(&mut self, input: &mut dyn Read<Error=Failure<R>>, id: PartId,
        segment: Segment, descriptor: &Descriptor, always: bool)
        -> Result<Option<F::Body>, Error<R,F::Error>>
    {
        if segment == Segment::Leaf {
            let info = BodyInfo { part: id, segment, media_type: &descriptor.media_type,
                encoding: &descriptor.encoding };
            if let Some(result) = self.factory.pull_leaf(info, input) {
                let body = result.map_err(Error::Factory)?;
                // A consumer may stop early. Complete the original segment
                // before a parent searches for siblings or commits the root.
                drain(input)?;
                return Ok(Some(body));
            }
        }
        let mut buffer = [0u8; 8192];
        let mut started = false;
        loop {
            let count = input.read(&mut buffer).map_err(failure)?;
            if count > buffer.len() { return Err(Error::InvalidReadCount); }
            if !started && (count != 0 || always) {
                self.factory.begin_body(BodyInfo { part: id, segment,
                    media_type: &descriptor.media_type,
                    encoding: if segment == Segment::Leaf { &descriptor.encoding } else { "binary" } })
                    .map_err(Error::Factory)?;
                started = true;
            }
            if count == 0 { break; }
            self.factory.write_body(&buffer[..count]).map_err(Error::Factory)?;
        }
        if started { self.factory.finish_body().map(Some).map_err(Error::Factory) } else { Ok(None) }
    }
    fn entity<R>(&mut self, input: &mut impl SpanRead<Error=Failure<R>>, parent: Option<PartId>,
        default_media: &str, depth: usize) -> Result<PartId,Error<R,F::Error>>
    {
        if depth >= self.config.max_depth { return Err(Error::DepthBudget); }
        if self.parts.len() >= self.config.max_parts { return Err(Error::PartBudget); }
        let block = headers::read(input, &mut self.bytes, &mut self.fields).map_err(|e| match e {
            headers::HeaderError::Read(e) => failure(e), headers::HeaderError::Budget => Error::HeaderBudget })?;
        let descriptor = descriptor::build(&block.fields, default_media);
        let id = PartId(self.parts.len());
        self.parts.try_reserve(1).map_err(|_| Error::Resource)?;
        self.parts.push(Part { parent, raw_header: block.raw, headers: block.headers,
            descriptor: descriptor.clone(), body: Body::Missing });
        let flat = self.config.recursion == Recursion::ExceptAttachedMessages && descriptor.attached;
        let body = if !flat && descriptor.media_type.starts_with("multipart/") && descriptor.boundary.is_some() {
            let boundary = descriptor.boundary.as_deref().ok_or(Error::InvalidState)?;
            let prefix = boundary::delimiter(boundary);
            let mut segment = Boundary::new(input, &prefix);
            let mut preamble = self.copy(&mut segment, id, Segment::Preamble, &descriptor, false)?;
            if preamble.is_none() && segment.had_content() {
                preamble = self.copy(&mut segment, id, Segment::Preamble, &descriptor, true)?;
            }
            let mut end = segment.end();
            let mut ended = segment.source_ended();
            drop(segment);
            let mut children = Vec::new();
            while matches!(end, Some(delimiter) if !delimiter.closing) && !ended {
                let mut segment = Boundary::new(input, &prefix);
                let default = if descriptor.media_type == "multipart/digest" { "message/rfc822" } else { "text/plain" };
                let child = self.entity(&mut segment, Some(id), default, depth + 1)?;
                drain(&mut segment)?;
                end = segment.end();
                ended = segment.source_ended();
                children.try_reserve(1).map_err(|_| Error::Resource)?;
                children.push(child);
            }
            let epilogue = if matches!(end, Some(delimiter) if delimiter.closing) { self.copy(input, id, Segment::Epilogue, &descriptor, false)? }
                else { self.framing_complete = false; None };
            // The attachment parser preserves an empty multipart object;
            // the ordinary message parser treats it as a missing body.
            if children.is_empty() && epilogue.is_none()
                && self.config.recursion != Recursion::ExceptAttachedMessages {
                if let Some(body) = preamble { self.factory.discard_body(body).map_err(Error::Factory)?; }
                Body::Missing
            } else { Body::Multipart { boundary: boundary.into(), preamble, epilogue, children } }
        } else if !flat && descriptor.media_type == "message/rfc822" && self.config.recursion != Recursion::OpaqueMessages {
            let child = {
                let mut decoded = transfer::Decoded::new(input, &descriptor.encoding);
                decoded.pending_space_limit = self.factory.pending_space_limit();
                self.entity(&mut decoded, Some(id), "text/plain", depth + 1)?
            };
            // A decoder may stop at padding; the containing encoded segment must
            // still be consumed so its parent's next delimiter is authoritative.
            drain(input)?;
            Body::Message(child)
        } else {
            Body::Leaf(self.copy(input, id, Segment::Leaf, &descriptor, true)?.ok_or(Error::InvalidState)?)
        };
        self.parts[id.0].body = body;
        Ok(id)
    }
}
fn drain<R,F>(input: &mut dyn Read<Error=Failure<R>>) -> Result<(),Error<R,F>> {
    let mut buffer = [0;8192];
    loop { let count = input.read(&mut buffer).map_err(failure)?;
        if count > buffer.len() { return Err(Error::InvalidReadCount); }
        if count == 0 { return Ok(()); }
    }
}
