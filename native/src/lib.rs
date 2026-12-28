use std::ffi::{c_int, c_void};
use std::panic::catch_unwind;

mod backdrop;
mod pixels;
mod video;

pub(crate) const MAX_PIXELS: usize = 4_194_304;

#[repr(C)]
#[derive(Default)]
pub(crate) struct AndroidBitmapInfo {
    pub(crate) width: u32,
    pub(crate) height: u32,
    pub(crate) stride: u32,
    pub(crate) format: i32,
    pub(crate) flags: u32,
}

#[link(name = "jnigraphics")]
extern "C" {
    pub(crate) fn AndroidBitmap_getInfo(env: *mut c_void, bitmap: *mut c_void, info: *mut AndroidBitmapInfo) -> c_int;
    pub(crate) fn AndroidBitmap_lockPixels(env: *mut c_void, bitmap: *mut c_void, address: *mut *mut c_void) -> c_int;
    pub(crate) fn AndroidBitmap_unlockPixels(env: *mut c_void, bitmap: *mut c_void) -> c_int;
}

extern "C" {
    fn lp_trim();
    fn lp_blur_stage_neon(
        pixels_ptr: *mut u8,
        stride: usize,
        temp: *mut u8,
        col_sums: *mut u16,
        width: usize,
        height: usize,
        radius: usize,
        passes: usize,
    );
}

pub(crate) struct PixelLock {
    pub(crate) env: *mut c_void,
    pub(crate) bitmap: *mut c_void,
}
impl Drop for PixelLock {
    fn drop(&mut self) {
        unsafe {
            AndroidBitmap_unlockPixels(self.env, self.bitmap);
        }
    }
}

// Deterministic startup parity guard verifying the hardware ARM NEON box-blur kernel against 0xd322b20f.
fn probe() -> bool {
    let mut rgba = [0u8; 7 * 5 * 4];
    let mut temp = [0u8; 7 * 5 * 4];
    let mut col_sums = [0u16; 7 * 4];
    for p in 0..35 {
        rgba[p * 4] = (((p * 3) * 73 + 19) % 256) as u8;
        rgba[p * 4 + 1] = (((p * 3 + 1) * 73 + 19) % 256) as u8;
        rgba[p * 4 + 2] = (((p * 3 + 2) * 73 + 19) % 256) as u8;
        rgba[p * 4 + 3] = 255;
    }
    unsafe {
        lp_blur_stage_neon(rgba.as_mut_ptr(), 7 * 4, temp.as_mut_ptr(), col_sums.as_mut_ptr(), 7, 5, 4, 3);
    }
    let mut hash = 2_166_136_261u32;
    for p in 0..35 {
        if rgba[p * 4 + 3] != 255 {
            return false;
        }
        for c in 0..3 {
            hash = (hash ^ rgba[p * 4 + c] as u32).wrapping_mul(16_777_619);
        }
    }
    let mut singleton = [123u8, 45, 67, 255];
    let mut scratch = [0u8; 4];
    let mut single_sums = [0u16; 4];
    unsafe {
        lp_blur_stage_neon(singleton.as_mut_ptr(), 4, scratch.as_mut_ptr(), single_sums.as_mut_ptr(), 1, 1, 4, 3);
    }
    hash == 0xd322b20f && singleton == [123, 45, 67, 255]
}

#[no_mangle]
pub extern "system" fn Java_local_launcherfix_RustBlur_probeNative(_env: *mut c_void, _class: *mut c_void) -> u8 {
    catch_unwind(probe).unwrap_or(false) as u8
}

#[no_mangle]
pub unsafe extern "system" fn Java_local_launcherfix_RustBlur_blurNative(
    env: *mut c_void,
    _class: *mut c_void,
    bitmap: *mut c_void,
) -> u8 {
    catch_unwind(|| backdrop::blur_and_dim_any(env, bitmap, 4, 3, 0)).unwrap_or(false) as u8
}

#[no_mangle]
pub extern "system" fn Java_local_launcherfix_RustBlur_trimNative(_env: *mut c_void, _class: *mut c_void) {
    let _ = catch_unwind(|| {
        backdrop::trim();
        unsafe {
            lp_trim();
        }
    });
}
