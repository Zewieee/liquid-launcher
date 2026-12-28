use std::ffi::{c_int, c_void};
use std::panic::catch_unwind;
use std::sync::Mutex;

use crate::{AndroidBitmapInfo, AndroidBitmap_getInfo, AndroidBitmap_lockPixels, PixelLock, MAX_PIXELS};

const MAX_RADIUS: usize = 64;
const MAX_PASSES: usize = 6;
const MAX_PHOTOFX_PIXELS: usize = 16_777_216; // Supports up to 4K UHD (3840x2160 = 8.29M px)

struct BackdropScratch {
    temp: Vec<u8>,
    col_sums: Vec<u16>,
}

static SCRATCH: Mutex<BackdropScratch> = Mutex::new(BackdropScratch {
    temp: Vec::new(),
    col_sums: Vec::new(),
});

// Linked from pixels_jni.c (-O3 -mfpu=neon -ffp-contract=off on armv7 & -O3 -ffp-contract=off on aarch64).
extern "C" {
    fn lp_check_opaque_rgba(base: *const u8, stride: usize, width: usize, height: usize) -> u8;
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
    fn lp_dim_rgba_neon(
        pixels_ptr: *mut u8,
        stride: usize,
        width: usize,
        height: usize,
        dim_argb: u32,
    );
    fn lp_sharpen_neon(
        pixels_ptr: *mut u8,
        stride: usize,
        row_scratch: *mut u8,
        width: usize,
        height: usize,
        amount: f32,
    );
    fn lp_read_photofx_stack(
        env: *mut c_void,
        arr: *mut c_void,
        effect_count: c_int,
        out_flat: *mut f32,
    ) -> u8;
    fn lp_photofx_neon(
        src_base: *const u8,
        src_stride: usize,
        dst_base: *mut u8,
        dst_stride: usize,
        width: usize,
        height: usize,
        flat_stack: *const f32,
        effect_count: usize,
    ) -> u8;
}

fn ensure_len_u8(buf: &mut Vec<u8>, len: usize) -> bool {
    if len > buf.len() && buf.try_reserve_exact(len - buf.len()).is_err() {
        return false;
    }
    buf.resize(len, 0);
    true
}

fn ensure_len_u16(buf: &mut Vec<u16>, len: usize) -> bool {
    if len > buf.len() && buf.try_reserve_exact(len - buf.len()).is_err() {
        return false;
    }
    buf.resize(len, 0);
    true
}

pub fn trim() {
    match SCRATCH.lock() {
        Ok(mut guard) => {
            guard.temp = Vec::new();
            guard.col_sums = Vec::new();
        }
        Err(poisoned) => {
            let mut guard = poisoned.into_inner();
            guard.temp = Vec::new();
            guard.col_sums = Vec::new();
        }
    }
}

pub(crate) unsafe fn blur_and_dim_any(
    env: *mut c_void,
    bitmap: *mut c_void,
    radius: usize,
    passes: usize,
    dim_argb: u32,
) -> bool {
    blur_impl(env, bitmap, radius as c_int, passes as c_int, 0, 0, dim_argb, 1, true)
}

unsafe fn blur_impl(
    env: *mut c_void,
    bitmap: *mut c_void,
    r1: c_int,
    p1: c_int,
    r2: c_int,
    p2: c_int,
    dim_argb: u32,
    min_dim: usize,
    require_opaque: bool,
) -> bool {
    if env.is_null() || bitmap.is_null() {
        return false;
    }
    if r1 < 1 || (r1 as usize) > MAX_RADIUS || p1 < 1 || (p1 as usize) > MAX_PASSES {
        return false;
    }
    let has_stage2 = r2 != 0 || p2 != 0;
    if has_stage2 && (r2 < 1 || (r2 as usize) > MAX_RADIUS || p2 < 1 || (p2 as usize) > MAX_PASSES) {
        return false;
    }

    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(env, bitmap, &mut info) != 0 || info.format != 1 {
        return false;
    }
    let (width, height, stride) = (info.width as usize, info.height as usize, info.stride as usize);
    if width < min_dim || height < min_dim || width == 0 || height == 0 {
        return false;
    }
    let Some(count) = width.checked_mul(height).filter(|&n| n <= MAX_PIXELS) else {
        return false;
    };
    let Some(row_bytes) = width.checked_mul(4).filter(|&n| n <= stride) else {
        return false;
    };
    let Some(temp_bytes) = count.checked_mul(4) else {
        return false;
    };
    if stride.checked_mul(height).filter(|&n| n <= isize::MAX as usize).is_none() {
        return false;
    }

    let mut address = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(env, bitmap, &mut address) != 0 {
        return false;
    }
    let _lock = PixelLock { env, bitmap };
    if address.is_null() {
        return false;
    }

    let base_ptr = address as *mut u8;
    if require_opaque && lp_check_opaque_rgba(base_ptr, stride, width, height) == 0 {
        return false;
    }

    let mut guard = match SCRATCH.lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };
    let BackdropScratch { temp, col_sums } = &mut *guard;
    if !ensure_len_u8(temp, temp_bytes) || !ensure_len_u16(col_sums, row_bytes) {
        return false;
    }

    lp_blur_stage_neon(
        base_ptr,
        stride,
        temp.as_mut_ptr(),
        col_sums.as_mut_ptr(),
        width,
        height,
        r1 as usize,
        p1 as usize,
    );
    if has_stage2 {
        lp_blur_stage_neon(
            base_ptr,
            stride,
            temp.as_mut_ptr(),
            col_sums.as_mut_ptr(),
            width,
            height,
            r2 as usize,
            p2 as usize,
        );
    }
    if (dim_argb >> 24) != 0 {
        lp_dim_rgba_neon(base_ptr, stride, width, height, dim_argb);
    }
    true
}

unsafe fn sharpen_impl(env: *mut c_void, bitmap: *mut c_void, amount: f32) -> bool {
    if env.is_null() || bitmap.is_null() || !amount.is_finite() || amount <= 0.0 {
        return false;
    }
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(env, bitmap, &mut info) != 0 || info.format != 1 {
        return false;
    }
    let (width, height, stride) = (info.width as usize, info.height as usize, info.stride as usize);
    if width < 3 || height < 3 {
        return false;
    }
    if width.checked_mul(height).filter(|&n| n <= MAX_PIXELS).is_none() {
        return false;
    }
    let Some(row_bytes) = width.checked_mul(4).filter(|&n| n <= stride) else {
        return false;
    };
    let Some(scratch_bytes) = row_bytes.checked_mul(3) else {
        return false;
    };
    if stride.checked_mul(height).filter(|&n| n <= isize::MAX as usize).is_none() {
        return false;
    }

    let mut address = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(env, bitmap, &mut address) != 0 {
        return false;
    }
    let _lock = PixelLock { env, bitmap };
    if address.is_null() {
        return false;
    }
    let base_ptr = address as *mut u8;
    if lp_check_opaque_rgba(base_ptr, stride, width, height) == 0 {
        return false;
    }

    let mut guard = match SCRATCH.lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };
    if !ensure_len_u8(&mut guard.temp, scratch_bytes) {
        return false;
    }
    lp_sharpen_neon(base_ptr, stride, guard.temp.as_mut_ptr(), width, height, amount);
    true
}

unsafe fn photofx_impl(
    env: *mut c_void,
    src_bitmap: *mut c_void,
    dst_bitmap: *mut c_void,
    flat_stack: *mut c_void,
    effect_count: c_int,
) -> bool {
    if env.is_null()
        || src_bitmap.is_null()
        || dst_bitmap.is_null()
        || src_bitmap == dst_bitmap
        || effect_count < 0
        || effect_count > 128
    {
        return false;
    }
    let mut flat = [0.0f32; 256];
    if lp_read_photofx_stack(env, flat_stack, effect_count, flat.as_mut_ptr()) == 0 {
        return false;
    }

    let mut src_info = AndroidBitmapInfo::default();
    let mut dst_info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(env, src_bitmap, &mut src_info) != 0
        || AndroidBitmap_getInfo(env, dst_bitmap, &mut dst_info) != 0
        || src_info.format != 1
        || dst_info.format != 1
        || src_info.width != dst_info.width
        || src_info.height != dst_info.height
    {
        return false;
    }
    let (width, height) = (src_info.width as usize, src_info.height as usize);
    let (src_stride, dst_stride) = (src_info.stride as usize, dst_info.stride as usize);
    if width == 0 || height == 0 {
        return false;
    }
    if width.checked_mul(height).filter(|&n| n <= MAX_PHOTOFX_PIXELS).is_none() {
        return false;
    }
    if width.checked_mul(4).filter(|&n| n <= src_stride && n <= dst_stride).is_none() {
        return false;
    }
    if src_stride.checked_mul(height).filter(|&n| n <= isize::MAX as usize).is_none()
        || dst_stride.checked_mul(height).filter(|&n| n <= isize::MAX as usize).is_none()
    {
        return false;
    }

    let mut src_addr = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(env, src_bitmap, &mut src_addr) != 0 {
        return false;
    }
    let _src_lock = PixelLock { env, bitmap: src_bitmap };
    if src_addr.is_null() {
        return false;
    }

    let mut dst_addr = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(env, dst_bitmap, &mut dst_addr) != 0 {
        return false;
    }
    let _dst_lock = PixelLock { env, bitmap: dst_bitmap };
    if dst_addr.is_null() || dst_addr == src_addr {
        return false;
    }

    let src_ptr = src_addr as *const u8;
    if lp_check_opaque_rgba(src_ptr, src_stride, width, height) == 0 {
        return false;
    }
    lp_photofx_neon(
        src_ptr,
        src_stride,
        dst_addr as *mut u8,
        dst_stride,
        width,
        height,
        flat.as_ptr(),
        effect_count as usize,
    ) != 0
}

#[no_mangle]
pub unsafe extern "system" fn Java_local_launcherfix_RustBlur_blurBackdropNative(
    env: *mut c_void,
    _class: *mut c_void,
    bitmap: *mut c_void,
    r1: c_int,
    p1: c_int,
    r2: c_int,
    p2: c_int,
) -> u8 {
    catch_unwind(|| blur_impl(env, bitmap, r1, p1, r2, p2, 0, 3, true)).unwrap_or(false) as u8
}

#[no_mangle]
pub unsafe extern "system" fn Java_local_launcherfix_RustBlur_blurAlphaNative(
    env: *mut c_void,
    _class: *mut c_void,
    bitmap: *mut c_void,
    radius: c_int,
    passes: c_int,
) -> u8 {
    catch_unwind(|| blur_impl(env, bitmap, radius, passes, 0, 0, 0, 3, false)).unwrap_or(false) as u8
}

#[no_mangle]
pub unsafe extern "system" fn Java_local_launcherfix_RustBlur_blurAndDimNative(
    env: *mut c_void,
    _class: *mut c_void,
    bitmap: *mut c_void,
    dim_argb: c_int,
) -> u8 {
    catch_unwind(|| blur_and_dim_any(env, bitmap, 4, 3, dim_argb as u32)).unwrap_or(false) as u8
}

#[no_mangle]
pub unsafe extern "system" fn Java_local_launcherfix_RustBlur_sharpenNative(
    env: *mut c_void,
    _class: *mut c_void,
    bitmap: *mut c_void,
    amount: f32,
) -> u8 {
    catch_unwind(|| sharpen_impl(env, bitmap, amount)).unwrap_or(false) as u8
}

#[no_mangle]
pub unsafe extern "system" fn Java_local_launcherfix_RustBlur_photoFxNative(
    env: *mut c_void,
    _class: *mut c_void,
    src_bitmap: *mut c_void,
    dst_bitmap: *mut c_void,
    flat_stack: *mut c_void,
    effect_count: c_int,
) -> u8 {
    catch_unwind(|| photofx_impl(env, src_bitmap, dst_bitmap, flat_stack, effect_count)).unwrap_or(false) as u8
}
