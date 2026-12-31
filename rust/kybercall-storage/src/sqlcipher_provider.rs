//! Pure-Rust cryptographic provider for SQLCipher (`-DSQLCIPHER_CRYPTO_CUSTOM`).
//!
//! Implements SQLCipher v4's `sqlcipher_provider` C ABI using audited RustCrypto crates
//! (`aes`, `cbc`, `hmac`, `sha2`, `sha1`, and `rand::rngs::OsRng`) so Kybercall compiles
//! identically on Windows, macOS, Linux, Android (`arm64-v8a` / `x86_64`), and iOS
//! without OpenSSL, Perl, or GNU Make.

use std::ffi::{c_char, c_int, c_uchar, c_void};
use std::ptr;
use std::slice;

use aes::Aes256;
use aes::cipher::{Array, BlockModeDecrypt, BlockModeEncrypt, KeyIvInit};
use hmac::{Hmac, KeyInit, Mac};
use rand::{TryRngCore, rngs::OsRng};
use sha1::Sha1;
use sha2::{Sha256, Sha512};

const SQLITE_OK: c_int = 0;
const SQLITE_ERROR: c_int = 1;

const SQLCIPHER_DECRYPT: c_int = 0;
const SQLCIPHER_ENCRYPT: c_int = 1;

const SQLCIPHER_HMAC_SHA1: c_int = 0;
const SQLCIPHER_HMAC_SHA256: c_int = 1;
const SQLCIPHER_HMAC_SHA512: c_int = 2;

const SQLCIPHER_PBKDF2_HMAC_SHA1: c_int = 0;
const SQLCIPHER_PBKDF2_HMAC_SHA256: c_int = 1;
const SQLCIPHER_PBKDF2_HMAC_SHA512: c_int = 2;

const AES256_KEY_SZ: c_int = 32;
const AES_IV_SZ: c_int = 16;
const AES_BLOCK_SZ: c_int = 16;

type Aes256CbcEnc = cbc::Encryptor<Aes256>;
type Aes256CbcDec = cbc::Decryptor<Aes256>;

/// Exact `#[repr(C)]` layout matching `struct sqlcipher_provider` in SQLCipher 4.21.0.
#[repr(C)]
pub struct SqlcipherProvider {
    pub init: Option<unsafe extern "C" fn() -> c_int>,
    pub shutdown: Option<unsafe extern "C" fn()>,
    pub get_provider_name: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    pub add_random: Option<
        unsafe extern "C" fn(ctx: *mut c_void, buffer: *const c_void, length: c_int) -> c_int,
    >,
    pub random:
        Option<unsafe extern "C" fn(ctx: *mut c_void, buffer: *mut c_void, length: c_int) -> c_int>,
    pub hmac: Option<
        unsafe extern "C" fn(
            ctx: *mut c_void,
            algorithm: c_int,
            hmac_key: *const c_uchar,
            key_sz: c_int,
            in_ptr: *const c_uchar,
            in_sz: c_int,
            in2_ptr: *const c_uchar,
            in2_sz: c_int,
            out: *mut c_uchar,
        ) -> c_int,
    >,
    pub kdf: Option<
        unsafe extern "C" fn(
            ctx: *mut c_void,
            algorithm: c_int,
            pass: *const c_uchar,
            pass_sz: c_int,
            salt: *const c_uchar,
            salt_sz: c_int,
            workfactor: c_int,
            key_sz: c_int,
            key: *mut c_uchar,
        ) -> c_int,
    >,
    pub cipher: Option<
        unsafe extern "C" fn(
            ctx: *mut c_void,
            mode: c_int,
            key: *const c_uchar,
            key_sz: c_int,
            iv: *const c_uchar,
            in_ptr: *const c_uchar,
            in_sz: c_int,
            out: *mut c_uchar,
        ) -> c_int,
    >,
    pub get_cipher: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    pub get_key_sz: Option<unsafe extern "C" fn(ctx: *mut c_void) -> c_int>,
    pub get_iv_sz: Option<unsafe extern "C" fn(ctx: *mut c_void) -> c_int>,
    pub get_block_sz: Option<unsafe extern "C" fn(ctx: *mut c_void) -> c_int>,
    pub get_hmac_sz: Option<unsafe extern "C" fn(ctx: *mut c_void, algorithm: c_int) -> c_int>,
    pub ctx_init: Option<unsafe extern "C" fn(ctx: *mut *mut c_void) -> c_int>,
    pub ctx_free: Option<unsafe extern "C" fn(ctx: *mut *mut c_void) -> c_int>,
    pub fips_status: Option<unsafe extern "C" fn(ctx: *mut c_void) -> c_int>,
    pub get_provider_version: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    pub next: *mut SqlcipherProvider,
}

/// Entrypoint invoked by `sqlcipher_extra_init` when compiled with
/// `-DSQLCIPHER_CRYPTO_CUSTOM=kybercall_sqlcipher_provider_setup`.
///
/// # Safety
/// `p` must be a valid, aligned pointer to a zero-initialized `SqlcipherProvider`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn kybercall_sqlcipher_provider_setup(p: *mut SqlcipherProvider) -> c_int {
    if p.is_null() {
        return SQLITE_ERROR;
    }
    let provider = unsafe { &mut *p };
    provider.init = None;
    provider.shutdown = None;
    provider.get_provider_name = Some(provider_name);
    provider.add_random = Some(provider_add_random);
    provider.random = Some(provider_random);
    provider.hmac = Some(provider_hmac);
    provider.kdf = Some(provider_kdf);
    provider.cipher = Some(provider_cipher);
    provider.get_cipher = Some(provider_get_cipher);
    provider.get_key_sz = Some(provider_get_key_sz);
    provider.get_iv_sz = Some(provider_get_iv_sz);
    provider.get_block_sz = Some(provider_get_block_sz);
    provider.get_hmac_sz = Some(provider_get_hmac_sz);
    provider.ctx_init = Some(provider_ctx_init);
    provider.ctx_free = Some(provider_ctx_free);
    provider.fips_status = Some(provider_fips_status);
    provider.get_provider_version = Some(provider_version);
    SQLITE_OK
}

unsafe extern "C" fn provider_name(_ctx: *mut c_void) -> *const c_char {
    c"kybercall-rustcrypto".as_ptr()
}

unsafe extern "C" fn provider_version(_ctx: *mut c_void) -> *const c_char {
    c"1.0.0".as_ptr()
}

unsafe extern "C" fn provider_get_cipher(_ctx: *mut c_void) -> *const c_char {
    c"aes-256-cbc".as_ptr()
}

unsafe extern "C" fn provider_get_key_sz(_ctx: *mut c_void) -> c_int {
    AES256_KEY_SZ
}

unsafe extern "C" fn provider_get_iv_sz(_ctx: *mut c_void) -> c_int {
    AES_IV_SZ
}

unsafe extern "C" fn provider_get_block_sz(_ctx: *mut c_void) -> c_int {
    AES_BLOCK_SZ
}

unsafe extern "C" fn provider_get_hmac_sz(_ctx: *mut c_void, algorithm: c_int) -> c_int {
    match algorithm {
        SQLCIPHER_HMAC_SHA1 => 20,
        SQLCIPHER_HMAC_SHA256 => 32,
        SQLCIPHER_HMAC_SHA512 => 64,
        _ => 0,
    }
}

unsafe extern "C" fn provider_ctx_init(ctx: *mut *mut c_void) -> c_int {
    if !ctx.is_null() {
        unsafe { *ctx = ptr::null_mut() };
    }
    SQLITE_OK
}

unsafe extern "C" fn provider_ctx_free(ctx: *mut *mut c_void) -> c_int {
    if !ctx.is_null() {
        unsafe { *ctx = ptr::null_mut() };
    }
    SQLITE_OK
}

unsafe extern "C" fn provider_fips_status(_ctx: *mut c_void) -> c_int {
    0
}

unsafe extern "C" fn provider_add_random(
    _ctx: *mut c_void,
    _buffer: *const c_void,
    _length: c_int,
) -> c_int {
    // OS CSPRNG (`OsRng`) already draws entropy directly from the kernel.
    SQLITE_OK
}

unsafe extern "C" fn provider_random(
    _ctx: *mut c_void,
    buffer: *mut c_void,
    length: c_int,
) -> c_int {
    if buffer.is_null() || length < 0 {
        return SQLITE_ERROR;
    }
    let out = unsafe { slice::from_raw_parts_mut(buffer.cast::<u8>(), length as usize) };
    match OsRng.try_fill_bytes(out) {
        Ok(()) => SQLITE_OK,
        Err(_) => SQLITE_ERROR,
    }
}

unsafe extern "C" fn provider_hmac(
    _ctx: *mut c_void,
    algorithm: c_int,
    hmac_key: *const c_uchar,
    key_sz: c_int,
    in_ptr: *const c_uchar,
    in_sz: c_int,
    in2_ptr: *const c_uchar,
    in2_sz: c_int,
    out: *mut c_uchar,
) -> c_int {
    if hmac_key.is_null() || in_ptr.is_null() || out.is_null() || key_sz < 0 || in_sz < 0 {
        return SQLITE_ERROR;
    }
    let key = unsafe { slice::from_raw_parts(hmac_key, key_sz as usize) };
    let data1 = unsafe { slice::from_raw_parts(in_ptr, in_sz as usize) };
    let data2 = if !in2_ptr.is_null() && in2_sz > 0 {
        Some(unsafe { slice::from_raw_parts(in2_ptr, in2_sz as usize) })
    } else {
        None
    };

    match algorithm {
        SQLCIPHER_HMAC_SHA1 => unsafe { compute_hmac::<Hmac<Sha1>>(key, data1, data2, out) },
        SQLCIPHER_HMAC_SHA256 => unsafe { compute_hmac::<Hmac<Sha256>>(key, data1, data2, out) },
        SQLCIPHER_HMAC_SHA512 => unsafe { compute_hmac::<Hmac<Sha512>>(key, data1, data2, out) },
        _ => SQLITE_ERROR,
    }
}

unsafe fn compute_hmac<M: Mac + KeyInit>(
    key: &[u8],
    data1: &[u8],
    data2: Option<&[u8]>,
    out: *mut c_uchar,
) -> c_int {
    let Ok(mut mac) = M::new_from_slice(key) else {
        return SQLITE_ERROR;
    };
    mac.update(data1);
    if let Some(d2) = data2 {
        mac.update(d2);
    }
    let digest = mac.finalize().into_bytes();
    unsafe {
        ptr::copy_nonoverlapping(digest.as_ptr(), out, digest.len());
    }
    SQLITE_OK
}

unsafe extern "C" fn provider_kdf(
    _ctx: *mut c_void,
    algorithm: c_int,
    pass: *const c_uchar,
    pass_sz: c_int,
    salt: *const c_uchar,
    salt_sz: c_int,
    workfactor: c_int,
    key_sz: c_int,
    key: *mut c_uchar,
) -> c_int {
    if pass.is_null()
        || salt.is_null()
        || key.is_null()
        || pass_sz < 0
        || salt_sz < 0
        || workfactor <= 0
        || key_sz <= 0
    {
        return SQLITE_ERROR;
    }
    let pass_bytes = unsafe { slice::from_raw_parts(pass, pass_sz as usize) };
    let salt_bytes = unsafe { slice::from_raw_parts(salt, salt_sz as usize) };
    let out_key = unsafe { slice::from_raw_parts_mut(key, key_sz as usize) };
    let iterations = workfactor as u32;

    let ok = match algorithm {
        SQLCIPHER_PBKDF2_HMAC_SHA1 => {
            pbkdf2_hmac::<Hmac<Sha1>>(pass_bytes, salt_bytes, iterations, out_key)
        }
        SQLCIPHER_PBKDF2_HMAC_SHA256 => {
            pbkdf2_hmac::<Hmac<Sha256>>(pass_bytes, salt_bytes, iterations, out_key)
        }
        SQLCIPHER_PBKDF2_HMAC_SHA512 => {
            pbkdf2_hmac::<Hmac<Sha512>>(pass_bytes, salt_bytes, iterations, out_key)
        }
        _ => false,
    };
    if ok { SQLITE_OK } else { SQLITE_ERROR }
}

/// RFC 2898 PBKDF2-HMAC generic over any `hmac::Mac` digest (`Sha1`, `Sha256`, `Sha512`).
pub(crate) fn pbkdf2_hmac<M: Mac + KeyInit + Clone>(
    password: &[u8],
    salt: &[u8],
    iterations: u32,
    out: &mut [u8],
) -> bool {
    let Ok(base_mac) = M::new_from_slice(password) else {
        return false;
    };
    let hash_len = <M as hmac::digest::OutputSizeUser>::output_size();
    let mut block_index: u32 = 1;
    let mut offset = 0usize;

    while offset < out.len() {
        let mut mac = base_mac.clone();
        mac.update(salt);
        mac.update(&block_index.to_be_bytes());
        let mut u = mac.finalize().into_bytes();
        let mut t = u.clone();

        for _ in 1..iterations {
            let mut next_mac = base_mac.clone();
            next_mac.update(&u);
            u = next_mac.finalize().into_bytes();
            for (dst, src) in t.iter_mut().zip(u.iter()) {
                *dst ^= *src;
            }
        }

        let take = (out.len() - offset).min(hash_len);
        out[offset..offset + take].copy_from_slice(&t[..take]);
        offset += take;
        block_index = block_index.wrapping_add(1);
    }
    true
}

unsafe extern "C" fn provider_cipher(
    _ctx: *mut c_void,
    mode: c_int,
    key: *const c_uchar,
    key_sz: c_int,
    iv: *const c_uchar,
    in_ptr: *const c_uchar,
    in_sz: c_int,
    out: *mut c_uchar,
) -> c_int {
    if key.is_null()
        || iv.is_null()
        || in_ptr.is_null()
        || out.is_null()
        || key_sz != AES256_KEY_SZ
        || in_sz < 0
        || !(in_sz as usize).is_multiple_of(AES_BLOCK_SZ as usize)
    {
        return SQLITE_ERROR;
    }

    let len = in_sz as usize;
    let key_slice = unsafe { slice::from_raw_parts(key, AES256_KEY_SZ as usize) };
    let iv_slice = unsafe { slice::from_raw_parts(iv, AES_IV_SZ as usize) };

    // Copy input to output safely (handles both aliasing `in == out` and separate buffers).
    unsafe {
        ptr::copy(in_ptr, out, len);
    }
    let buf = unsafe { slice::from_raw_parts_mut(out, len) };

    let mut key_arr = [0u8; 32];
    let mut iv_arr = [0u8; 16];
    key_arr.copy_from_slice(key_slice);
    iv_arr.copy_from_slice(iv_slice);

    match mode {
        SQLCIPHER_ENCRYPT => {
            let mut enc = Aes256CbcEnc::new(&Array::from(key_arr), &Array::from(iv_arr));
            for chunk in buf.as_chunks_mut::<16>().0 {
                let mut block = Array::from(*chunk);
                enc.encrypt_block(&mut block);
                chunk.copy_from_slice(&block);
            }
            SQLITE_OK
        }
        SQLCIPHER_DECRYPT => {
            let mut dec = Aes256CbcDec::new(&Array::from(key_arr), &Array::from(iv_arr));
            for chunk in buf.as_chunks_mut::<16>().0 {
                let mut block = Array::from(*chunk);
                dec.decrypt_block(&mut block);
                chunk.copy_from_slice(&block);
            }
            SQLITE_OK
        }
        _ => SQLITE_ERROR,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pbkdf2_matches_rfc6070_and_sha256_vectors() {
        // RFC 6070 PBKDF2-HMAC-SHA1: password="password", salt="salt", c=2, dkLen=20
        let mut out_sha1 = [0u8; 20];
        assert!(pbkdf2_hmac::<Hmac<Sha1>>(b"password", b"salt", 2, &mut out_sha1));
        assert_eq!(
            hex::encode(out_sha1),
            "ea6c014dc72d6f8ccd1ed92ace1d41f0d8de8957"
        );

        // RFC 7914 / standard PBKDF2-HMAC-SHA256: password="password", salt="salt", c=2, dkLen=32
        let mut out_sha256 = [0u8; 32];
        assert!(pbkdf2_hmac::<Hmac<Sha256>>(b"password", b"salt", 2, &mut out_sha256));
        assert_eq!(
            hex::encode(out_sha256),
            "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43"
        );

        // Standard PBKDF2-HMAC-SHA512: password="password", salt="salt", c=2, dkLen=32
        let mut out_sha512 = [0u8; 32];
        assert!(pbkdf2_hmac::<Hmac<Sha512>>(b"password", b"salt", 2, &mut out_sha512));
        assert_eq!(
            hex::encode(out_sha512),
            "e1d9c16aa681708a45f5c7c4e215ceb66e011a2e9f0040713f18aefdb866d53c"
        );
    }

    #[test]
    fn aes256_cbc_provider_roundtrip_separate_and_in_place() {
        let key = [0x42u8; 32];
        let iv = [0x24u8; 16];
        let pt = [0xABu8; 64];
        let mut ct = [0u8; 64];
        let mut dec = [0u8; 64];

        unsafe {
            assert_eq!(
                provider_cipher(
                    ptr::null_mut(),
                    SQLCIPHER_ENCRYPT,
                    key.as_ptr(),
                    32,
                    iv.as_ptr(),
                    pt.as_ptr(),
                    64,
                    ct.as_mut_ptr()
                ),
                SQLITE_OK
            );
            assert_ne!(ct, pt);
            assert_eq!(
                provider_cipher(
                    ptr::null_mut(),
                    SQLCIPHER_DECRYPT,
                    key.as_ptr(),
                    32,
                    iv.as_ptr(),
                    ct.as_ptr(),
                    64,
                    dec.as_mut_ptr()
                ),
                SQLITE_OK
            );
            assert_eq!(dec, pt);

            // In-place encrypt + decrypt
            let mut inplace = pt;
            assert_eq!(
                provider_cipher(
                    ptr::null_mut(),
                    SQLCIPHER_ENCRYPT,
                    key.as_ptr(),
                    32,
                    iv.as_ptr(),
                    inplace.as_ptr(),
                    64,
                    inplace.as_mut_ptr()
                ),
                SQLITE_OK
            );
            assert_eq!(inplace, ct);
            assert_eq!(
                provider_cipher(
                    ptr::null_mut(),
                    SQLCIPHER_DECRYPT,
                    key.as_ptr(),
                    32,
                    iv.as_ptr(),
                    inplace.as_ptr(),
                    64,
                    inplace.as_mut_ptr()
                ),
                SQLITE_OK
            );
            assert_eq!(inplace, pt);
        }
    }
}
