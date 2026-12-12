use dolby_vision::rpu::dovi_rpu::DoviRpu;
use jni::objects::{JByteArray, JClass};
use jni::sys::{jbyteArray, jint};
use jni::JNIEnv;

/// Takes one RPU NAL unit (type 62, with its two header bytes, without a start code) and gives it
/// back rewritten in the asked libdovi mode: 2 turns profile 7 into 8.1, 3 turns profile 5 into 8.1.
/// Gives null when the unit cannot be read, so the caller keeps what it had.
#[no_mangle]
pub extern "system" fn Java_com_morivia_tv_data_DoviNative_convert<'local>(
    env: JNIEnv<'local>,
    _owner: JClass<'local>,
    nal: JByteArray<'local>,
    mode: jint,
) -> jbyteArray {
    let rewritten = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let bytes = env.convert_byte_array(&nal).ok()?;
        let out = rewrite(&bytes, mode as u8)?;
        env.byte_array_from_slice(&out).ok()
    }));
    match rewritten {
        Ok(Some(array)) => array.into_raw(),
        _ => std::ptr::null_mut(),
    }
}

fn rewrite(nal: &[u8], mode: u8) -> Option<Vec<u8>> {
    let mut rpu = DoviRpu::parse_unspec62_nalu(nal).ok()?;
    rpu.convert_with_mode(mode).ok()?;
    rpu.write_hevc_unspec62_nalu().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// MORIVIA_RPU points at a profile 7 metadata file from dovi_tool's public test set.
    #[test]
    fn turns_profile_7_into_81() {
        let Ok(path) = std::env::var("MORIVIA_RPU") else { return };
        let file = std::fs::read(path).unwrap();
        // The file is one unit behind a start code; the app passes it with the 7C01 header.
        let mut nal = vec![0x7C, 0x01];
        nal.extend_from_slice(&file[4..]);
        let before = DoviRpu::parse_unspec62_nalu(&nal).unwrap();
        let out = rewrite(&nal, 2).unwrap();
        let after = DoviRpu::parse_unspec62_nalu(&out).unwrap();
        assert_eq!(before.dovi_profile, 7);
        assert_eq!(after.dovi_profile, 8);
        assert_eq!(&out[..2], &[0x7C, 0x01]);
        println!("in {} bytes, out {} bytes", nal.len(), out.len());
    }

    #[test]
    fn refuses_rubbish() {
        assert!(rewrite(&[0x7C, 0x01, 0x19, 0x00, 0x00], 2).is_none());
        assert!(rewrite(&[], 2).is_none());
    }
}
