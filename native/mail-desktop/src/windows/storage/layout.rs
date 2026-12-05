//! System-font dialog geometry. The ring supplements, never replaces, the file list.
pub(super) const DIALOG: u16 = 4200;
pub(super) const SUMMARY: i32 = 4201;
pub(super) const CHART: i32 = 4202;
pub(super) const FILES: i32 = 4204;
pub(super) const REFRESH: i32 = 4206;
pub(super) const FILE_LABEL: i32 = 4208;
pub(super) const ADDITIONAL: i32 = 4210;
pub(super) const CLOSE: i32 = 2;

#[derive(Default, Clone, Copy, PartialEq, Eq, Debug)]
struct Area { x: i32, y: i32, w: i32, h: i32 }
impl Area {
    fn at(x: i32, y: i32, w: i32, h: i32) -> Self {
        Self { x, y, w: w.max(0), h: h.max(0) }
    }
}
struct Metrics { margin: i32, gap: i32, line: i32, button: i32, widths: [i32; 2], chart: i32, legend_rows_height: i32 }
struct Frame { summary: Area, chart: Area, label: Area, list: Area, additional: Area, actions: [Area; 2] }
fn frame(w: i32, h: i32, m: &Metrics, summary_h: i32, additional_h: i32) -> Frame {
    let mx = m.margin.min(w / 8);
    let my = m.margin.min(h / 10);
    let width = w - 2 * mx;
    let height = h - 2 * my;
    let [a,b] = m.widths;
    let gap = m.gap;
    // Stack long translated actions instead of squeezing either text label.
    let stacked = width < a + gap + b;
    let n = if stacked { 2 } else { 1 };
    let vg = gap.min(height / (n + 2));
    let bh = m.button.min((height - (n - 1) * vg) / n);
    let by = h - my - bh;
    let actions = if stacked {
        [Area::at(mx, by - vg - bh, width, bh), Area::at(mx, by, width, bh)]
    } else {
        [Area::at(mx + width - b - gap - a, by, a, bh), Area::at(mx + width - b, by, b, bh)]
    };
    let mut bottom = (actions[0].y - vg).max(my);
    let extra_h = additional_h.min((bottom - my - 3 * (m.line + vg)).max(0));
    let additional = Area::at(mx, bottom - extra_h, width, extra_h);
    if extra_h > 0 { bottom = (additional.y - vg).max(my); }
    let sh = summary_h.min((bottom - my - 2 * (m.line + vg)).max(0));
    let summary = Area::at(mx, my, width, sh);
    let top = if sh > 0 { (my + sh + vg).min(bottom) } else { my };
    let room = bottom - top;
    let label_h = m.line.min(room);
    let lgap = (gap/2).min(room - label_h);
    let mut chart = Area::default();
    let (mut lx, mut ly, mut lw) = (mx, top, width);
    let desired = m.chart.min(room);
    if desired >= 3 * m.line && width >= desired + gap + 13 * m.line {
        chart = Area::at(mx, top + (room - desired)/2, desired, desired);
        lx += desired + gap; lw -= desired + gap;
    } else {
        let size = m.chart.min(width).min(room - label_h - lgap - m.legend_rows_height - gap);
        if size >= 3 * m.line {
            chart = Area::at(mx + (width - size)/2, top, size, size);
            ly += size + gap;
        }
    }
    let label = Area::at(lx, ly, lw, label_h);
    let list_y = ly + label_h + lgap;
    let list = Area::at(lx, list_y, lw, bottom - list_y);
    Frame { summary, chart, label, list, additional, actions }
}

#[cfg(windows)]
mod native {
    use super::*;
    use super::super::super::api::{
        GetClientRect, GetDpiForWindow, GetWindowLongPtrW, Hwnd, Point, Rect, SendMessageW,
        SetWindowPos,
    };
    #[repr(C)]
    #[derive(Default)]
    struct Size { cx:i32, cy:i32 }
    #[repr(C)]
    struct MonitorInfo { cb: u32, monitor: Rect, work: Rect, flags: u32 }
    #[repr(C)]
    struct Track { reserved:Point, max:Point, position:Point, min_track:Point, max_track:Point }
    #[link(name="user32")]
    unsafe extern "system" {
        fn GetDlgItem(root:Hwnd, id:i32) -> Hwnd;
        fn MapDialogRect(root:Hwnd,r:*mut Rect) -> i32;
        fn GetWindowRect(root:Hwnd,r:*mut Rect) -> i32;
        fn GetDC(window:Hwnd)->isize;
        fn ReleaseDC(window:Hwnd,dc:isize)->i32;
        fn GetWindowTextW(window:Hwnd, text:*mut u16,n:i32)->i32;
        fn DrawTextW(dc:isize, text:*const u16,n:i32,r:*mut Rect,flags:u32)->i32;
        fn MonitorFromWindow(window:Hwnd,flags:u32)->isize;
        fn GetMonitorInfoW(monitor:isize,info:*mut MonitorInfo)->i32;
    }
    #[link(name="gdi32")]
    unsafe extern "system" {
        fn SelectObject(dc:isize,obj:isize) -> isize;
    }

    fn block(root:Hwnd,id:i32,width:i32)->i32 {
        let mut text=[0u16;512];
        unsafe {
            let ctl=GetDlgItem(root,id);
            if ctl == 0 {return 0}
            let n=GetWindowTextW(ctl,text.as_mut_ptr(),text.len() as i32);
            if n<=0{return 0}
            let dc=GetDC(ctl);
            if dc==0{return 0}
            let font=SendMessageW(ctl,0x31,0,0); // WM_GETFONT
            let old=if font!=0{SelectObject(dc,font)}else{0};
            let mut r=Rect{right:width.max(1),..Default::default()};
            // DT_CALCRECT | DT_NOPREFIX | DT_WORDBREAK: native style/source text.
            let height=DrawTextW(dc,text.as_ptr(),n,&mut r,0x400 | 0x800 | 0x10);
            if old!=0 && old!=-1{SelectObject(dc,old);}
            ReleaseDC(ctl,dc);height.max(0)
        }
    }
    fn metrics(root:Hwnd)->Metrics{
        unsafe {
            let mut units=Rect{right:4,bottom:8,..Default::default()};
            let dpi=GetDpiForWindow(root).max(96) as i32;
            if MapDialogRect(root,&mut units)==0 {units.right=7*dpi/96;units.bottom=15*dpi/96;}
            let measured=block(root,FILE_LABEL,i32::MAX/4);
            let line=units.bottom.max(measured).max(1).min(4096);
            let gap=(line/3).max(2);
            let mut height=(line + 2*gap).max(1);
            let mut widths=[0;2];
            for (out,id) in widths.iter_mut().zip([REFRESH,CLOSE]){
                let mut size=Size::default();
                let button=GetDlgItem(root,id);
                if button!=0{ SendMessageW(button,0x1601,0,(&mut size as *mut Size) as isize); } // BCM_GETIDEALSIZE
                *out=size.cx.clamp(0,16384).max(52*units.right.max(1)/4);
                height=height.max(size.cy.clamp(0,8192));
            }
            let list=GetDlgItem(root,FILES);
            let row=if list!=0{SendMessageW(list,0x1a1,0,0)}else{0}; // LB_GETITEMHEIGHT
            let row=if (1..=4096).contains(&row){row as i32}else{line+gap};
            // Reserve every populated category, including external message files;
            // a narrow window must give the accessible list priority over the ring.
            let count=if list!=0{SendMessageW(list,0x18b,0,0)}else{0}; // LB_GETCOUNT
            let count=i32::try_from(count).unwrap_or(0).max(0);
            let legend_rows_height=count.saturating_mul(row).saturating_add((4*dpi+95)/96);
            Metrics{legend_rows_height,margin:(line*2/3).max(3),gap,line,button:height,widths,chart:(128*dpi/96).max(1)}
        }
    }
    fn place(root:Hwnd,id:i32,r:Area){
        unsafe{
            let child=GetDlgItem(root,id);
            if child==0{return}
            // Preserve tab order and never focus a control during resize. Do
            // not use IsWindowVisible; its value depends on the parent's state.
            let show=r.w>0 && r.h>0;
            let style=GetWindowLongPtrW(child,-16) as u32;
            let visible=(style&0x10000000)!=0;
            if !show && !visible {return}
            let visibility=match (show,visible){(true,false)=>0x40,(false,true)=>0x80,_=>0};
            SetWindowPos(child,0,r.x,r.y,r.w,r.h,0x4|0x10|visibility);
        }
    }
    pub(super) fn apply(root:Hwnd, has_additional:bool) {
        let mut r=Rect::default();
        if unsafe{GetClientRect(root,&mut r)}==0 || r.right<=0 || r.bottom<=0{return}
        let m=metrics(root);
        let width=(r.right-2*m.margin.min(r.right/8)).max(1);
        let f=frame(r.right,r.bottom,&m,block(root,SUMMARY,width),
            if has_additional{block(root,ADDITIONAL,width)}else{0});
        for (id,area) in [(SUMMARY,f.summary),(CHART,f.chart),(FILE_LABEL,f.label),(FILES,f.list),
                          (ADDITIONAL,f.additional),(REFRESH,f.actions[0]),(CLOSE,f.actions[1])]{
            place(root,id,area);
        }
    }
    // Receives the MINMAXINFO pointer supplied by WM_GETMINMAXINFO.
    pub(super) unsafe fn min_track(root:Hwnd,lparam:isize){
        let Some(bounds)=(unsafe{(lparam as *mut Track).as_mut()})else{return};
        let (mut window,mut client)=(Rect::default(),Rect::default());
        if unsafe{GetWindowRect(root,&mut window)}==0 || unsafe{GetClientRect(root,&mut client)}==0{return}
        let m=metrics(root);
        let mut info=MonitorInfo{cb:std::mem::size_of::<MonitorInfo>() as u32,monitor:Rect::default(),work:Rect::default(),flags:0};
        let monitor=unsafe{MonitorFromWindow(root,2)}; // nearest monitor's real work area
        let limited=monitor!=0 && unsafe{GetMonitorInfoW(monitor,&mut info)}!=0;
        let client_w=(12*m.line).max(m.widths[0].max(m.widths[1])+2*m.margin);
        let client_h=(7*m.line+2*m.button+6*m.gap).max(1);
        let w=client_w+(window.right-window.left-client.right).max(0);
        let h=client_h+(window.bottom-window.top-client.bottom).max(0);
        if limited{
            bounds.min_track.x=w.max(bounds.min_track.x).min((info.work.right-info.work.left).max(1));
            bounds.min_track.y=h.max(bounds.min_track.y).min((info.work.bottom-info.work.top).max(1));
        }else{
            bounds.min_track.x=w.max(bounds.min_track.x);bounds.min_track.y=h.max(bounds.min_track.y);
        }
    }
}
#[cfg(windows)]
pub(super) fn apply(root:isize,has_additional:bool){native::apply(root,has_additional);}
#[cfg(windows)]
pub(super) unsafe fn min_track(root:isize,lparam:isize){unsafe{native::min_track(root,lparam);}}

#[cfg(test)]
mod tests {
    use super::*;
    fn visible(r:Area)->bool{r.w>0&&r.h>0}
    fn overlap(a:Area,b:Area)->bool {
        visible(a)&&visible(b)&&a.x<b.x+b.w&&b.x<a.x+a.w&&a.y<b.y+b.h&&b.y<a.y+a.h
    }
    fn metrics(line:i32)->Metrics{
        Metrics{margin:line*2/3,gap:line/3,line,button:line*3/2,widths:[130,110],chart:128,legend_rows_height:5*(line+6)+4}
    }
    #[test]
    fn all_controls_fit_without_overlap_at_compact_wide_and_large_text_sizes(){
        for w in [1,79,160,220,320,480,700,960] {
            for h in [1,85,170,220,320,400,700] {
                for line in [12,16,24,32,54] {
                    for extra in [0,line*2]{
                        let f=frame(w,h,&metrics(line),2*line,extra);
                        let all=[f.summary,f.chart,f.label,f.list,f.additional,f.actions[0],f.actions[1]];
                        for (i,&a) in all.iter().enumerate().filter(|(_,r)|visible(**r)) {
                            assert!(a.x>=0&&a.y>=0&&a.x+a.w<=w&&a.y+a.h<=h,"{w}×{h}: {a:?}");
                            assert!(all[..i].iter().all(|&b|!overlap(a,b)));
                        }
                        if w>=160&&h>=170{assert!(f.actions.iter().all(|r|visible(*r)))}
                        if extra==0{assert!(!visible(f.additional))}
                    }
                }
            }
        }
    }
    #[test]
    fn shorter_windows_keep_legend_before_chart_and_translation_buttons_stack(){
        let m=metrics(20);
        let wide=frame(730,307,&m,20,20);
        assert!(visible(wide.chart)&&wide.chart.x+wide.chart.w<wide.list.x);
        let narrow=frame(320,480,&m,40,20);
        assert!(narrow.chart.y+narrow.chart.h<=narrow.label.y&&narrow.list.h>=m.legend_rows_height);
        let short=frame(190,250,&m,20,0);
        assert!(!visible(short.chart)&&short.list.h>=m.line);
        assert!(short.actions[0].y+short.actions[0].h<short.actions[1].y);
    }
}
