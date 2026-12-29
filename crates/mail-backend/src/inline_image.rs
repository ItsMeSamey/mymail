//! Exact local raster admission for passive mail. No URL loads or pixel
//! decoding here: the platform raster decoder only receives bounded data.
use mailcraft_html::{Block, BlockKind, Picture};
use mailcraft_mime::Attachment;

const MAX_BYTES: usize = 2 * 1024 * 1024;
const MAX_PIXELS: u64 = 8_000_000;
// Conservative padded coefficient sites visited across JPEG scans, also
// charged across the message. PNG charges pixels rather than scan sites.
const MAX_SCAN_WORK: u64 = 64_000_000;
const MAX_PROGRESSIVE_SCANS: usize = 32;
const MAX_ATTEMPTS: usize = 32;
const MAX_PICTURES: usize = 16;

fn crc32(bytes:&[u8])->u32{
    let mut crc=!0u32;
    for &b in bytes{
        crc^=u32::from(b);
        for _ in 0..8{crc=(crc>>1)^(0xedb88320u32 & 0u32.wrapping_sub(crc&1));}
    }
    !crc
}

fn png_dimensions(bytes: &[u8]) -> Option<(u32,u32)> {
    if !bytes.starts_with(b"\x89PNG\r\n\x1a\n") { return None; }
    let mut at=8usize;
    let mut dimensions=None;
    let mut idat=false;
    // Bound structure scanning as well as compressed payload size. Reject
    // APNG and unknown critical chunks, not just their declared MIME.
    for _ in 0..4096 {
        let n=u32::from_be_bytes(bytes.get(at..at.checked_add(4)?)?.try_into().ok()?) as usize;
        let tag=bytes.get(at+4..at+8)?;
        let end=at.checked_add(8)?.checked_add(n)?;
        let data=bytes.get(at+8..end)?;
        let next=end.checked_add(4)?;
        let crc=u32::from_be_bytes(bytes.get(end..next)?.try_into().ok()?);
        match tag {
            b"IHDR" if dimensions.is_none() && at==8 && n==13 => {
                if crc32(bytes.get(at+4..end)?)!=crc{return None;}
                let w=u32::from_be_bytes(data[..4].try_into().ok()?);
                let h=u32::from_be_bytes(data[4..8].try_into().ok()?);
                let depth=data[8];
                let valid=match data[9] {
                    0=>matches!(depth,1|2|4|8|16),2|4|6=>matches!(depth,8|16),3=>matches!(depth,1|2|4|8),_=>false
                };
                if !valid || data[10]!=0 || data[11]!=0 || data[12]>1 { return None; }
                dimensions=Some((w,h));
            }
            b"IHDR"|b"acTL"|b"fcTL"|b"fdAT"=>return None,
            b"IDAT" if dimensions.is_some()=>idat|=n>0,
            b"PLTE" if dimensions.is_some() && !idat && n>0 && n<=768 && n%3==0=>{},
            b"IEND" if n==0 && idat && next==bytes.len()=>return dimensions,
            // Only small static metadata. In particular, do not hand
            // compressed text/ICC or animation chunks to Android/Qt.
            b"tRNS" if dimensions.is_some() && !idat && (1..=256).contains(&n)=>{},
            b"gAMA" if dimensions.is_some() && n==4=>{},
            b"cHRM" if dimensions.is_some() && n==32=>{},
            b"sRGB" if dimensions.is_some() && n==1=>{},
            b"pHYs" if dimensions.is_some() && n==9=>{},
            b"bKGD" if dimensions.is_some() && matches!(n,1|2|6)=>{},
            b"sBIT" if dimensions.is_some() && (1..=4).contains(&n)=>{},
            b"tIME" if dimensions.is_some() && n==7=>{},
            b"tEXt" if dimensions.is_some() && n<=4096=>{},
            _=>return None,
        }
        at=next;
    }
    None
}

fn jpeg_dimensions(bytes: &[u8]) -> Option<(u32,u32,u64)> {
    if !bytes.starts_with(b"\xff\xd8") {return None;}
    let mut at=2usize;
    let mut dimensions=None;
    let mut scan=false;
    let mut scans=0usize;
    let mut work=0u64;
    let mut progressive=false;
    let mut components=0usize;
    let mut ids=[0u8;3];
    let mut factors=[0u64;3];
    let mut max_h=0u64;
    let mut max_v=0u64;
    let mut dc_seen=0u8;
    // Scan bounded compressed bytes; support static baseline/progressive
    // 8-bit grayscale/RGB JPEG only. Reject extra image starts or SOF
    // markers that could replace dimensions midstream.
    for _ in 0..4096 {
        if scan {
            loop {
                let offset=bytes.get(at..)?.iter().position(|&b|b==0xff)?;
                at=at.checked_add(offset)?.checked_add(1)?;
                while *bytes.get(at)?==0xff {at+=1;}
                let marker=*bytes.get(at)?;
                at+=1;
                if marker==0 || (0xd0..=0xd7).contains(&marker) {continue;}
                at-=2;
                break;
            }
            scan=false;
        }
        if *bytes.get(at)?!=0xff {return None;}
        at+=1;
        while *bytes.get(at)?==0xff {at+=1;}
        let marker=*bytes.get(at)?;
        at+=1;
        if marker==0xd9 {
            let (w,h)=dimensions?;
            return (scans>0 && dc_seen==(1u8<<components)-1 && at==bytes.len()).then_some((w,h,work));
        }
        if matches!(marker,0|1|0xd0..=0xd8) {return None;}
        let n=u16::from_be_bytes(bytes.get(at..at+2)?.try_into().ok()?) as usize;
        if n<2 {return None;}
        let end=at.checked_add(n)?;
        let data=bytes.get(at+2..end)?;
        match marker {
            0xc0|0xc2 if dimensions.is_none() && scans==0 => {
                if data.len()<6 || data[0]!=8 || !matches!(data[5],1|3)
                    || data.len()!=6+usize::from(data[5])*3 {return None;}
                let w=u16::from_be_bytes(data[3..5].try_into().ok()?) as u32;
                let h=u16::from_be_bytes(data[1..3].try_into().ok()?) as u32;
                if w<=1 || h<=1 || w>8192 || h>8192 || u64::from(w)*u64::from(h)>MAX_PIXELS{return None;}
                progressive=marker==0xc2;
                components=usize::from(data[5]);
                for (i,part) in data[6..].chunks_exact(3).enumerate(){
                    let h=u64::from(part[1]>>4);
                    let v=u64::from(part[1]&15);
                    if ids[..i].contains(&part[0]) || !(1..=4).contains(&h) || !(1..=4).contains(&v) || part[2]>3{return None;}
                    ids[i]=part[0];factors[i]=h*v;max_h=max_h.max(h);max_v=max_v.max(v);
                }
                if factors.iter().sum::<u64>()>10{return None;}
                dimensions=Some((w,h));
            }
            0xc0..=0xc3|0xc5..=0xc7|0xc9..=0xcb|0xcd..=0xcf|0xdc=>return None,
            0xda => {
                if dimensions.is_none() || data.len()<4 || !matches!(data[0],1..=3)
                    || data.len()!=4+usize::from(data[0])*2 {return None;}
                let count=usize::from(data[0]);
                if count>components{return None;}
                scans+=1;
                if scans>(if progressive{MAX_PROGRESSIVE_SCANS}else{components}){return None;}
                let mut selected=0u8;
                let mut blocks_per_mcu=0u64;
                for part in data[1..1+count*2].chunks_exact(2){
                    let i=ids[..components].iter().position(|&id|id==part[0])?;
                    let bit=1u8<<i;
                    if selected&bit!=0 || (part[1]>>4)>3 || (part[1]&15)>3{return None;}
                    selected|=bit;blocks_per_mcu+=factors[i];
                }
                let ss=data[1+count*2];let se=data[2+count*2];
                let approx=data[3+count*2];let ah=approx>>4;let al=approx&15;
                if progressive{
                    if ss>se || se>63 || ah>13 || al>13 || (ah!=0 && ah!=al+1)
                        || (ss==0 && se!=0) || (ss!=0 && count!=1){return None;}
                    if ss==0 && ah==0{
                        if dc_seen&selected!=0{return None;}
                        dc_seen|=selected;
                    }else if dc_seen&selected!=selected{return None;}
                }else{
                    if ss!=0 || se!=63 || approx!=0 || dc_seen&selected!=0{return None;}
                    dc_seen|=selected;
                }
                let (w,h)=dimensions?;
                // Padded interleaved MCU grid is also a conservative
                // upper bound for a noninterleaved component scan.
                let cols=u64::from(w).div_ceil(8*max_h);
                let rows=u64::from(h).div_ceil(8*max_v);
                work=work.checked_add(cols*rows*blocks_per_mcu*64)?;
                if work>MAX_SCAN_WORK{return None;}
                scan=true;
            }
            // Tables, comments, application metadata. Other extension
            // markers (hierarchical/multiframe/JPEG-LS) fail closed.
            0xc4|0xdb|0xdd|0xe0..=0xef|0xfe=>{},
            _=>return None,
        }
        at=end;
    }
    None
}

/// Only the fixed-size JPEG generated by the mail profile editor fits its settings record.
pub fn is_mail_thumbnail(bytes: &[u8]) -> bool {
    bytes.len() <= 23_500 && matches!(jpeg_dimensions(bytes), Some((144, 144, _)))
}

fn raster_cost(mime:&str,bytes:&[u8])->Option<(u64,u64)>{
    if bytes.is_empty() || bytes.len()>MAX_BYTES {return None;}
    let (w,h,work)=match mime{
        "image/png"=>{let (w,h)=png_dimensions(bytes)?;(w,h,u64::from(w)*u64::from(h))},
        "image/jpeg"=>jpeg_dimensions(bytes)?,
        _=>return None,
    };
    // Ignore actual one-pixel tracking art, even with a misleading
    // HTML width/height. Both axes and total decoder work are bounded.
    let pixels=u64::from(w)*u64::from(h);
    (w>1 && h>1 && w<=8192 && h<=8192 && pixels<=MAX_PIXELS).then_some((pixels,work))
}

#[derive(Default)]
struct Budget{attempts:usize,count:usize,bytes:usize,pixels:u64,work:u64}
impl Budget{
    fn admit(&mut self,mime:&str,picture:Picture)->Option<Picture>{
        if self.count>=MAX_PICTURES || picture.len()>MAX_BYTES.saturating_sub(self.bytes){return None;}
        let (pixels,work)=raster_cost(mime,&picture)?;
        if pixels>MAX_PIXELS.saturating_sub(self.pixels)||work>MAX_SCAN_WORK.saturating_sub(self.work){return None;}
        self.count+=1;self.bytes+=picture.len();self.pixels+=pixels;self.work+=work;
        Some(picture)
    }
}

fn local_picture(attachments:&[Attachment],src:&str,data:Option<Picture>)->Option<(&'static str,Picture)>{
    let (scheme,id)=src.split_once(':')?;
    if scheme.eq_ignore_ascii_case("cid"){
        if id.is_empty() || id.len()>512 || !mailcraft_html::is_safe_url(src){return None;}
        // Exact case-sensitive local ID; reject ambiguity even if the
        // other duplicate is not marked inline. Never search by filename.
        let mut matches=attachments.iter().filter(|a|a.content_id==id);
        let a=matches.next()?;
        if matches.next().is_some() || !a.inline {return None;}
        let mime=match a.mime.as_str(){"image/png"=>"image/png","image/jpeg"=>"image/jpeg",_=>return None};
        Some((mime,Picture(a.data.clone())))
    }else if scheme.eq_ignore_ascii_case("data"){
        let mime=match id{"image/png"=>"image/png","image/jpeg"=>"image/jpeg",_=>return None};
        Some((mime,data?))
    }else{None}
}

fn has_data(blocks:&[Block])->bool{
    blocks.iter().any(|b|match &b.kind{
        BlockKind::Image{src,..}=>matches!(src.as_str(),"data:image/png"|"data:image/jpeg"),
        BlockKind::Table(t)=>t.rows.iter().any(|r|r.cells.iter().any(|c|!c.held && has_data(&c.blocks))),
        _=>false,
    })
}

fn discard_pictures(blocks:&mut [Block]){
    for b in blocks{
        match &mut b.kind{
            BlockKind::Image{data,..}=>*data=None,
            BlockKind::Table(t)=>{
                if let Some(p)=t.bg_picture.as_mut(){p.data=None;}
                for row in &mut t.rows{for cell in &mut row.cells{
                    if let Some(p)=cell.bg_picture.as_mut(){p.data=None;}
                    discard_pictures(&mut cell.blocks);
                }}
            }
            _=>{}
        }
    }
}

fn resolve(blocks:&mut [Block],attachments:&[Attachment],budget:&mut Budget)->bool{
    let mut visible=false;
    for b in blocks{
        // parse() uses reading rather than compose font caps. Preserve
        // the prior bounded glyph sizing in messages with data pictures.
        for span in &mut b.spans{if let Some(size)=span.size.as_mut(){*size=(*size).min(32);}}
        match &mut b.kind{
            BlockKind::Image{src,width,height,data,..}=>{
                let existing=data.take();
                if matches!(width,Some(0..=1)) || matches!(height,Some(0..=1)) {continue;}
                if !mailcraft_html::is_embedded(src) || budget.attempts>=MAX_ATTEMPTS {continue;}
                budget.attempts+=1;
                if let Some((mime,picture))=local_picture(attachments,src,existing){
                    *data=budget.admit(mime,picture);
                    visible|=data.is_some();
                }
            }
            BlockKind::Table(t)=>{
                // Background resources are not rendered by this backend;
                // do not retain decoded picture bytes behind a box.
                if let Some(p)=t.bg_picture.as_mut(){p.data=None;}
                for row in &mut t.rows{for cell in &mut row.cells{
                    if let Some(p)=cell.bg_picture.as_mut(){p.data=None;}
                    if !cell.held {visible|=resolve(&mut cell.blocks,attachments,budget);}
                    else{discard_pictures(&mut cell.blocks);}
                }}
            }
            _=>{}
        }
    }
    visible
}

// Previously a body containing only remote pictures was discarded even
// if its typed linked picture was an independently safe action.
// Keep just those offered non-tracking linked labels in an image-only
// body. Do not make unlinked, held, tiny or unsafe remote pictures visible,
// and never change the local-raster or ordinary text-body paths.
fn retain_linked_actions(blocks: &mut Vec<Block>) {
    blocks.retain_mut(|b| match &mut b.kind {
        BlockKind::Image { src, width, height, link, .. } =>
            mailcraft_html::is_offered(src, *width, *height)
                && crate::passive_action::linked_picture_label(&b.spans, link.as_deref(), src, *width, *height).is_some(),
        BlockKind::Table(t) => {
            let mut visible = false;
            for row in &mut t.rows {
                for cell in &mut row.cells {
                    if cell.held { cell.blocks.clear(); }
                    else {
                        retain_linked_actions(&mut cell.blocks);
                        visible |= !cell.blocks.is_empty();
                    }
                }
            }
            visible
        }
        _ => false,
    });
}

pub(crate) fn blocks(source:&str,attachments:&[Attachment])->Vec<Block>{
    // Existing total admitted HTML input cap stays in mail_file::read.
    // parse() only decodes data URI to bytes, not image pixels. Invoke it
    // only where parse_text already found a supported visible data image.
    if source.len()>mailcraft_html::MAX_INPUT{return Vec::new();}
    let mut blocks=mailcraft_html::parse_text(source);
    if has_data(&blocks){blocks=mailcraft_html::parse(source);}
    let local=resolve(&mut blocks,attachments,&mut Budget::default());
    if !local && !mailcraft_html::has_text(&blocks){retain_linked_actions(&mut blocks);}
    blocks
}

pub(crate) fn blocks_for_env(source:&str,attachments:&[Attachment],env:&mailcraft_html::Env)->Vec<Block>{
    if source.len()>mailcraft_html::MAX_INPUT{return Vec::new();}
    let mut blocks=mailcraft_html::parse_in(source,env).blocks;
    let local=resolve(&mut blocks,attachments,&mut Budget::default());
    if !local && !mailcraft_html::has_text(&blocks){retain_linked_actions(&mut blocks);}
    blocks
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::Arc;
    // Valid synthetic 4x4 static RGB PNG, no external/user image.
    const PNG64:&str="iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==";
    const PNG:&[u8]=&[137,80,78,71,13,10,26,10,0,0,0,13,73,72,68,82,0,0,0,4,0,0,0,4,8,2,0,0,0,38,147,9,41,0,0,0,16,73,68,65,84,120,156,99,16,104,248,0,71,12,196,113,0,98,82,24,1,174,202,35,55,0,0,0,0,73,69,78,68,174,66,96,130];
    fn png_chunk(tag:&[u8;4],data:&[u8])->Vec<u8>{
        let mut out=(data.len() as u32).to_be_bytes().to_vec();
        out.extend_from_slice(tag);out.extend_from_slice(data);
        let crc=crc32(&out[4..]);out.extend_from_slice(&crc.to_be_bytes());out
    }
    fn dimensions_png(w:u32,h:u32)->Vec<u8>{
        let mut data=w.to_be_bytes().to_vec();data.extend_from_slice(&h.to_be_bytes());
        data.extend_from_slice(&[8,2,0,0,0]);
        let mut out=PNG[..8].to_vec();out.extend(png_chunk(b"IHDR",&data));out.extend_from_slice(&PNG[33..]);out
    }
    fn jpeg_header(w:u16,h:u16)->Vec<u8>{
        // Header/marker framing only, not a decoded image.
        let mut out=vec![0xff,0xd8,0xff,0xc0,0,11,8];
        out.extend_from_slice(&h.to_be_bytes());out.extend_from_slice(&w.to_be_bytes());
        out.extend_from_slice(&[1,1,0x11,0,0xff,0xda,0,8,1,1,0,0,63,0,0x10,0xff,0xd9]);out
    }
    fn progressive_header(w:u16,h:u16,ac_scans:usize)->Vec<u8>{
        let mut out=jpeg_header(w,h)[..15].to_vec();out[3]=0xc2;
        out.extend_from_slice(&[0xff,0xda,0,8,1,1,0,0,0,0,0x10]); // initial DC
        for _ in 0..ac_scans{
            out.extend_from_slice(&[0xff,0xda,0,8,1,1,0,1,63,0,0x10]); // bounded AC marker
        }
        out.extend_from_slice(&[0xff,0xd9]);out
    }
    #[test]
    fn profile_thumbnail_requires_the_expected_jpeg_canvas() {
        assert!(is_mail_thumbnail(&jpeg_header(144, 144)));
        assert!(!is_mail_thumbnail(&jpeg_header(145, 144)));
        assert!(!is_mail_thumbnail(&jpeg_header(144, 143)));
        assert!(!is_mail_thumbnail(&jpeg_header(144, 144)[..20]));
        assert!(!is_mail_thumbnail(&[0; 23_501]));
    }

    fn jpeg_interleaved()->Vec<u8>{
        vec![0xff,0xd8,0xff,0xc0,0,17,8,0,16,0,16,3,
             1,0x22,0,2,0x11,0,3,0x11,0,
             0xff,0xda,0,12,3,1,0,2,0,3,0,0,63,0,0x10,0xff,0xd9]
    }
    fn attachment(id:&str,inline:bool,mime:&str)->Attachment{
        Attachment{name:"fixture.png".into(),mime:mime.into(),content_id:id.into(),inline,data:Arc::new(PNG.to_vec())}
    }
    fn pictures(blocks:&[Block])->Vec<&Picture>{
        let mut out=Vec::new();
        for b in blocks{match &b.kind{
            BlockKind::Image{data:Some(p),..}=>out.push(p),
            BlockKind::Table(t)=>for row in &t.rows{for c in &row.cells{out.extend(pictures(&c.blocks));}},
            _=>{}
        }}
        out
    }
    #[test]
    fn static_local_raster_header_limits_and_rejections(){
        assert_eq!(raster_cost("image/png",PNG),Some((16,16)));
        assert_eq!(raster_cost("image/jpeg",&jpeg_header(4,4)),Some((16,64)));
        for bad in [dimensions_png(100_000,100_000),dimensions_png(1,200),dimensions_png(4096,4096),PNG[..24].to_vec()]{
            assert_eq!(raster_cost("image/png",&bad),None);
        }
        let mut bad_crc=PNG.to_vec();bad_crc[29]^=1;
        assert_eq!(raster_cost("image/png",&bad_crc),None);
        for forbidden in [b"acTL",b"iCCP",b"zTXt",b"iTXt"]{
            let mut bad=PNG[..33].to_vec();bad.extend(png_chunk(forbidden,&[0;8]));bad.extend_from_slice(&PNG[33..]);
            assert_eq!(raster_cost("image/png",&bad),None);
        }
        assert_eq!(raster_cost("image/jpeg",&jpeg_header(65535,65535)),None);
        let mut bad=jpeg_header(4,4);bad[3]=0xc3;
        assert_eq!(raster_cost("image/jpeg",&bad),None);
        let mut bad=jpeg_header(4,4);bad.extend_from_slice(&jpeg_header(4,4));
        assert_eq!(raster_cost("image/jpeg",&bad),None);
        assert_eq!(raster_cost("image/svg+xml",PNG),None);
        assert_eq!(raster_cost("image/jpeg",PNG),None);
    }
    #[test]
    fn jpeg_component_sampling_and_scan_work_are_bounded(){
        let valid=jpeg_interleaved();
        assert_eq!(raster_cost("image/jpeg",&valid),Some((256,384)));
        for (index,value) in [(13,0x00),(13,0x51),(13,0x44),(15,1),(14,4),
                              (28,1),(28,99),(29,0x40)]{
            let mut bad=valid.clone();bad[index]=value;
            assert_eq!(raster_cost("image/jpeg",&bad),None,"marker byte {index}");
        }
        let mut repeated=jpeg_header(4,4);
        repeated.truncate(repeated.len()-2);
        repeated.extend_from_slice(&[0xff,0xda,0,8,1,1,0,0,63,0,0x10,0xff,0xd9]);
        assert_eq!(raster_cost("image/jpeg",&repeated),None);
        assert_eq!(raster_cost("image/jpeg",&progressive_header(4,4,1)),Some((16,128)));
        assert!(raster_cost("image/jpeg",&progressive_header(4,4,MAX_PROGRESSIVE_SCANS)).is_none());
        assert!(raster_cost("image/jpeg",&progressive_header(2800,2800,8)).is_none());
        let mut budget=Budget{work:MAX_SCAN_WORK-63,..Budget::default()};
        assert!(budget.admit("image/jpeg",Picture(Arc::new(jpeg_header(4,4)))).is_none());
    }
    #[test]
    fn cid_exact_unique_inline_and_repeated_budget(){
        let a=attachment("logo@fixture.invalid",true,"image/png");
        let markup="<img src='cid:logo@fixture.invalid'>";
        let found=blocks(markup,std::slice::from_ref(&a));
        let images=pictures(&found);assert_eq!(images.len(),1);
        assert!(Arc::ptr_eq(&images[0].0,&a.data));
        for alternative in [
            attachment("logo@fixture.invalid",false,"image/png"),
            attachment("Logo@fixture.invalid",true,"image/png"),
            attachment("logo@fixture.invalid",true,"image/svg+xml"),
        ]{assert!(pictures(&blocks(markup,&[alternative])).is_empty());}
        assert!(pictures(&blocks(markup,&[a.clone(),attachment("logo@fixture.invalid",false,"image/png")])).is_empty());
        let repeats=markup.repeat(80);
        assert_eq!(pictures(&blocks(&repeats,std::slice::from_ref(&a))).len(),MAX_PICTURES);
        assert!(pictures(&blocks("<img src='cid:logo@fixture.invalid' width='1'>",&[a])).is_empty());
        let mut budget=Budget::default();
        let huge=Picture(Arc::new(dimensions_png(2800,2800)));
        assert!(budget.admit("image/png",huge.clone()).is_some());
        assert!(budget.admit("image/png",huge).is_none());
        let mut budget=Budget{bytes:MAX_BYTES-PNG.len()+1,..Budget::default()};
        assert!(budget.admit("image/png",Picture(Arc::new(PNG.to_vec()))).is_none());
    }
    #[test]
    fn image_only_retains_just_safe_offered_linked_alt_in_both_looks() {
        let valid="<a href='https://example.org/go'><img src='https://assets.example.org/button.png' width='120' alt='Open invoice'></a>";
        let unrelated="<img src='https://assets.example.org/other.png' width='120' alt='unlinked'>";
        let unsafe_action="<a href='javascript:alert(1)'><img src='https://assets.example.org/other2.png' width='120' alt='unsafe'></a>";
        let tiny="<a href='https://example.org/tiny'><img src='https://assets.example.org/tiny.png' width='2' alt='tracking'></a>";
        let blank="<a href='https://example.org/blank'><img src='https://assets.example.org/blank.png' width='120' alt='   '></a>";
        let hidden=format!("<div style='display:none'>{valid}</div>");
        let long=format!("<a href='https://example.org/long'><img src='https://assets.example.org/long.png' width='120' alt='{}'></a>","x".repeat(257));
        let combined=format!("{valid}{unrelated}{unsafe_action}{tiny}{blank}");
        let env=mailcraft_html::Env::for_pane(320.0,true);
        for typed in [blocks(&combined,&[]),blocks_for_env(&combined,&[],&env)] {
            let offered=mailcraft_html::images(&typed);
            let links:Vec<_>=offered.iter().filter_map(|b|match &b.kind{
                BlockKind::Image{link,..}=>link.as_deref(),_=>None,
            }).collect();
            assert_eq!(links,["https://example.org/go"]);
            assert_eq!(offered.len(),1);
            assert!(pictures(&typed).is_empty(),"remote action never admits a raster");
        }
        for bad in [unrelated,unsafe_action,tiny,blank,hidden.as_str(),long.as_str()]{
            assert!(blocks(bad,&[]).is_empty(),"{bad}");
            assert!(blocks_for_env(bad,&[],&env).is_empty(),"{bad}");
        }
    }

    #[test]
    fn image_only_mime_and_data_uri_preserve_local_body_without_network(){
        let mime=format!("Subject: Fixture\r\nMIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=parts\r\n\r\n--parts\r\nContent-Type: text/html\r\n\r\n<img src='cid:logo@fixture.invalid'>\r\n--parts\r\nContent-Type: image/png\r\nContent-ID: <logo@fixture.invalid>\r\nContent-Transfer-Encoding: base64\r\n\r\n{PNG64}\r\n--parts--\r\n");
        let letter=crate::mail_file::read(mime.as_bytes()).unwrap();
        assert_eq!(pictures(&letter.blocks).len(),1);
        assert_eq!(pictures(&letter.blocks)[0].0.as_slice(),PNG);
        let data=format!("<img src='data:image/png;base64,{PNG64}'>");
        let letter=crate::mail_file::read(format!("Subject: Fixture\r\nContent-Type: text/html\r\n\r\n{data}").as_bytes()).unwrap();
        assert_eq!(pictures(&letter.blocks).len(),1);
        assert_eq!(pictures(&letter.blocks)[0].0.as_slice(),PNG);
        let malformed="<p>Text remains</p><img src='data:image/png;base64,AAAA'><img src='https://example.invalid/a.png'>";
        let rendered=blocks(malformed,&[]);
        assert!(mailcraft_html::has_text(&rendered));assert!(pictures(&rendered).is_empty());
        assert!(blocks("<img src='https://example.invalid/a.png'>",&[]).is_empty());
        assert!(pictures(&blocks("<p>Hello</p><img src='data:image/svg+xml,%3Csvg%3E'>",&[])).is_empty());
    }
}
