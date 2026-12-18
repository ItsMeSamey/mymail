//! Only the reader worker touches WIC. Never pass an apartment-bound COM
//! object, provider location or attachment file handle to the window.
use std::borrow::Cow;
use ::windows::Win32::{
    Graphics::Imaging::*,
    System::Com::{CoCreateInstance, CoInitializeEx, CoUninitialize, CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED},
};

pub(crate) struct InlineRaster {
    encoded: Box<[u8]>,
    size: (i32, i32),
}

impl InlineRaster {
    pub(crate) fn bytes(&self) -> &[u8] { &self.encoded }
    pub(crate) fn size(&self) -> (i32, i32) { self.size }
}

struct Apartment;
impl Drop for Apartment {
    fn drop(&mut self) { unsafe { CoUninitialize() } }
}

pub(super) fn prepare(encoded: Cow<'_, [u8]>, size: (i32, i32), live: impl Fn() -> bool) -> Option<InlineRaster> {
    if !live() { return None; }
    // Admission bounded the input to 128 KiB and at most 512 by 512. Decode
    // the entire single frame here; parsing its signature is insufficient.
    // The fixed system PNG class never probes third-party image handlers.
    unsafe {
        CoInitializeEx(None, COINIT_MULTITHREADED).ok().ok()?;
        let _apartment = Apartment;
        let factory: IWICImagingFactory =
            CoCreateInstance(&CLSID_WICImagingFactory, None, CLSCTX_INPROC_SERVER).ok()?;
        let stream = factory.CreateStream().ok()?;
        // The transfer buffer stays borrowed only for this synchronous decode.
        // Drop the decoder and stream before retaining or moving any bytes.
        stream.InitializeFromMemory(encoded.as_ref()).ok()?;
        let decoder: IWICBitmapDecoder =
            CoCreateInstance(&CLSID_WICPngDecoder, None, CLSCTX_INPROC_SERVER).ok()?;
        decoder.Initialize(&stream, WICDecodeMetadataCacheOnDemand).ok()?;
        if !live() || decoder.GetFrameCount().ok()? != 1 { return None; }
        let frame = decoder.GetFrame(0).ok()?;
        let (mut w, mut h) = (0, 0);
        frame.GetSize(&raw mut w, &raw mut h).ok()?;
        if (w as i32, h as i32) != size || !live() { return None; }
        let pixels = WICConvertBitmapSource(&GUID_WICPixelFormat32bppPBGRA, &frame).ok()?;
        let stride = w * 4;
        // Decode sequential strips to cap scratch at 32 KiB and check for
        // a superseding message between strips.
        let mut scratch = vec![0u8; stride as usize * h.min(16) as usize];
        for y in (0..h).step_by(16) {
            if !live() { return None; }
            let strip = WICRect { X: 0, Y: y as i32, Width: w as i32, Height: (h - y).min(16) as i32 };
            pixels.CopyPixels(&strip, stride, &mut scratch).ok()?;
        }
    }
    // Only a live, fully decoded image needs storage beyond the worker callback.
    live().then(|| InlineRaster {
        encoded: encoded.into_owned().into_boxed_slice(),
        size: super::gate::fit(size.0, size.1, 256, 192),
    })
}

#[test]
fn inline_result_outlives_borrowed_or_owned_transfer_bytes() {
    // Same one-pixel PNG as Fixture::populate_inline_png, after MIME decoding.
    const PNG: &[u8] = b"\x89PNG\x0d\x0a\x1a\x0a\x00\x00\x00\x0dIHDR\x00\x00\
        \x00\x01\x00\x00\x00\x01\x08\x06\x00\x00\x00\x1f\x15\xc4\x89\x00\x00\x00\
        \x0dIDATx\x9cc\x90\x0f\xdc\xf3\x1f\x00\x03\xeb\x02,\
        ]\xb9\xf4\x18\x00\x00\x00\x00IEND\xaeB`\x82";
    let borrowed = {
        let bytes = PNG.to_vec();
        prepare(Cow::Borrowed(&bytes), (1, 1), || true).unwrap()
    };
    assert_eq!(borrowed.bytes(), PNG);
    assert_eq!(borrowed.size(), (1, 1));
    let owned = prepare(Cow::Owned(PNG.to_vec()), (1, 1), || true).unwrap();
    assert_eq!(owned.bytes(), borrowed.bytes());
    assert!(prepare(Cow::Borrowed(PNG), (1, 1), || false).is_none());
    assert!(prepare(Cow::Borrowed(PNG), (1, 2), || true).is_none());
}
