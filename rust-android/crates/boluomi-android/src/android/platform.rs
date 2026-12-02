//! Platform calls that cannot be expressed in pure Rust on Android:
//! `HttpURLConnection` for TLS, and Android Keystore for the file key.
//! These are JNI calls into the platform. There is no project Java source.

use android_activity::AndroidApp;
use jni::objects::{JObject, JValue};
use jni::JavaVM;

const KEY_ALIAS: &str = "boluomi-file-key";

pub fn load_or_create_file_key(app: &AndroidApp) -> Option<[u8; 32]> {
    let path = app.internal_data_path()?.join("file-key.bin");
    if let Ok(bytes) = std::fs::read(&path) {
        if let Ok(opened) = keystore(app, false, &bytes) {
            if opened.len() == 32 {
                return opened.try_into().ok();
            }
        }
    }
    let created = boluomi_core::cloud::random_bytes(32);
    let sealed = keystore(app, true, &created).ok()?;
    std::fs::write(path, sealed).ok()?;
    created.try_into().ok()
}

pub fn open_url(app: &AndroidApp, url: &str) -> Result<(), String> {
    if !url.starts_with("https://") {
        return Err("只打开 https 链接".into());
    }
    with_env(app, |env| {
        let activity = unsafe { JObject::from_raw(app.activity_as_ptr().cast()) };
        let action = env.new_string("android.intent.action.VIEW").map_err(|error| error.to_string())?;
        let url_value = env.new_string(url).map_err(|error| error.to_string())?;
        let uri = env.call_static_method("android/net/Uri", "parse", "(Ljava/lang/String;)Landroid/net/Uri;", &[JValue::Object(&url_value)]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
        let intent = env.new_object("android/content/Intent", "(Ljava/lang/String;Landroid/net/Uri;)V", &[JValue::Object(&action), JValue::Object(&uri)]).map_err(|error| error.to_string())?;
        if let Err(error) = env.call_method(&activity, "startActivity", "(Landroid/content/Intent;)V", &[JValue::Object(&intent)]) {
            let _ = env.exception_clear();
            return Err(error.to_string());
        }
        if env.exception_check().map_err(|error| error.to_string())? {
            let _ = env.exception_clear();
            return Err("系统拒绝打开浏览器".into());
        }
        Ok(())
    })
}

pub fn http(app: &AndroidApp, method: &str, url: &str, headers: &[(String, String)], body: &[u8]) -> Result<(i32, Vec<u8>), String> {
    with_env(app, |env| {
        let url_value = env.new_string(url).map_err(|error| error.to_string())?;
        let url_obj = env.new_object("java/net/URL", "(Ljava/lang/String;)V", &[JValue::Object(&url_value)]).map_err(|error| error.to_string())?;
        let connection = env.call_method(&url_obj, "openConnection", "()Ljava/net/URLConnection;", &[]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
        let verb = env.new_string(method).map_err(|error| error.to_string())?;
        env.call_method(&connection, "setRequestMethod", "(Ljava/lang/String;)V", &[JValue::Object(&verb)]).map_err(|error| error.to_string())?;
        env.call_method(&connection, "setConnectTimeout", "(I)V", &[JValue::Int(15000)]).map_err(|error| error.to_string())?;
        env.call_method(&connection, "setReadTimeout", "(I)V", &[JValue::Int(60000)]).map_err(|error| error.to_string())?;
        for (name, value) in headers {
            let name = env.new_string(name).map_err(|error| error.to_string())?;
            let value = env.new_string(value).map_err(|error| error.to_string())?;
            env.call_method(&connection, "setRequestProperty", "(Ljava/lang/String;Ljava/lang/String;)V", &[JValue::Object(&name), JValue::Object(&value)]).map_err(|error| error.to_string())?;
        }
        if !body.is_empty() {
            env.call_method(&connection, "setDoOutput", "(Z)V", &[JValue::Bool(1)]).map_err(|error| error.to_string())?;
            let stream = env.call_method(&connection, "getOutputStream", "()Ljava/io/OutputStream;", &[]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
            let bytes = env.byte_array_from_slice(body).map_err(|error| error.to_string())?;
            env.call_method(&stream, "write", "([B)V", &[JValue::Object(&bytes)]).map_err(|error| error.to_string())?;
            env.call_method(&stream, "flush", "()V", &[]).map_err(|error| error.to_string())?;
        }
        let status = env.call_method(&connection, "getResponseCode", "()I", &[]).map_err(|error| error.to_string())?.i().map_err(|error| error.to_string())?;
        let stream = match env.call_method(&connection, "getInputStream", "()Ljava/io/InputStream;", &[]) {
            Ok(value) => value.l().map_err(|error| error.to_string())?,
            Err(_) => {
                let _ = env.exception_clear();
                env.call_method(&connection, "getErrorStream", "()Ljava/io/InputStream;", &[]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?
            }
        };
        Ok((status, read_stream(env, &stream)?))
    })
}

fn keystore(app: &AndroidApp, encrypt: bool, bytes: &[u8]) -> Result<Vec<u8>, String> {
    with_env(app, |env| {
        let alias = env.new_string(KEY_ALIAS).map_err(|error| error.to_string())?;
        let store_name = env.new_string("AndroidKeyStore").map_err(|error| error.to_string())?;
        let store = env.call_static_method("java/security/KeyStore", "getInstance", "(Ljava/lang/String;)Ljava/security/KeyStore;", &[JValue::Object(&store_name)]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
        let null_obj = JObject::null();
        env.call_method(&store, "load", "(Ljava/io/InputStream;[C)V", &[JValue::Object(&null_obj), JValue::Object(&null_obj)]).map_err(|error| error.to_string())?;
        let exists = env.call_method(&store, "containsAlias", "(Ljava/lang/String;)Z", &[JValue::Object(&alias)]).map_err(|error| error.to_string())?.z().map_err(|error| error.to_string())?;
        if !exists {
            generate_key(env, &alias)?;
        }
        let key = env.call_method(&store, "getKey", "(Ljava/lang/String;[C)Ljava/security/Key;", &[JValue::Object(&alias), JValue::Object(&null_obj)]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
        let transformation = env.new_string("AES/GCM/NoPadding").map_err(|error| error.to_string())?;
        let cipher = env.call_static_method("javax/crypto/Cipher", "getInstance", "(Ljava/lang/String;)Ljavax/crypto/Cipher;", &[JValue::Object(&transformation)]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
        if encrypt {
            env.call_method(&cipher, "init", "(ILjava/security/Key;)V", &[JValue::Int(1), JValue::Object(&key)]).map_err(|error| error.to_string())?;
            let input = env.byte_array_from_slice(bytes).map_err(|error| error.to_string())?;
            let encrypted = env.call_method(&cipher, "doFinal", "([B)[B", &[JValue::Object(&input)]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
            let iv = env.call_method(&cipher, "getIV", "()[B", &[]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
            let mut out = byte_array(env, iv)?;
            out.extend(byte_array(env, encrypted)?);
            Ok(out)
        } else {
            if bytes.len() < 13 {
                return Err("密钥封装太短".into());
            }
            let iv = env.byte_array_from_slice(&bytes[..12]).map_err(|error| error.to_string())?;
            let spec = env.new_object("javax/crypto/spec/GCMParameterSpec", "(I[B)V", &[JValue::Int(128), JValue::Object(&iv)]).map_err(|error| error.to_string())?;
            env.call_method(&cipher, "init", "(ILjava/security/Key;Ljava/security/spec/AlgorithmParameterSpec;)V", &[JValue::Int(2), JValue::Object(&key), JValue::Object(&spec)]).map_err(|error| error.to_string())?;
            let input = env.byte_array_from_slice(&bytes[12..]).map_err(|error| error.to_string())?;
            let plain = env.call_method(&cipher, "doFinal", "([B)[B", &[JValue::Object(&input)]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
            byte_array(env, plain)
        }
    })
}

fn generate_key<'a>(env: &mut jni::JNIEnv<'a>, alias: &JObject<'_>) -> Result<(), String> {
    let aes = env.new_string("AES").map_err(|error| error.to_string())?;
    let provider = env.new_string("AndroidKeyStore").map_err(|error| error.to_string())?;
    let generator = env.call_static_method("javax/crypto/KeyGenerator", "getInstance", "(Ljava/lang/String;Ljava/lang/String;)Ljavax/crypto/KeyGenerator;", &[JValue::Object(&aes), JValue::Object(&provider)]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
    let builder = env.new_object("android/security/keystore/KeyGenParameterSpec$Builder", "(Ljava/lang/String;I)V", &[JValue::Object(alias), JValue::Int(3)]).map_err(|error| error.to_string())?;
    let gcm = env.new_string("GCM").map_err(|error| error.to_string())?;
    let modes = env.new_object_array(1, "java/lang/String", &gcm).map_err(|error| error.to_string())?;
    env.call_method(&builder, "setBlockModes", "([Ljava/lang/String;)Landroid/security/keystore/KeyGenParameterSpec$Builder;", &[JValue::Object(&modes)]).map_err(|error| error.to_string())?;
    let padding_name = env.new_string("NoPadding").map_err(|error| error.to_string())?;
    let paddings = env.new_object_array(1, "java/lang/String", &padding_name).map_err(|error| error.to_string())?;
    env.call_method(&builder, "setEncryptionPaddings", "([Ljava/lang/String;)Landroid/security/keystore/KeyGenParameterSpec$Builder;", &[JValue::Object(&paddings)]).map_err(|error| error.to_string())?;
    let spec = env.call_method(&builder, "build", "()Landroid/security/keystore/KeyGenParameterSpec;", &[]).map_err(|error| error.to_string())?.l().map_err(|error| error.to_string())?;
    env.call_method(&generator, "init", "(Ljava/security/spec/AlgorithmParameterSpec;)V", &[JValue::Object(&spec)]).map_err(|error| error.to_string())?;
    env.call_method(&generator, "generateKey", "()Ljavax/crypto/SecretKey;", &[]).map_err(|error| error.to_string())?;
    Ok(())
}

fn read_stream(env: &mut jni::JNIEnv<'_>, stream: &JObject<'_>) -> Result<Vec<u8>, String> {
    let buffer = env.new_byte_array(8192).map_err(|error| error.to_string())?;
    let mut out = Vec::new();
    loop {
        let count = env.call_method(stream, "read", "([B)I", &[JValue::Object(&buffer)]).map_err(|error| error.to_string())?.i().map_err(|error| error.to_string())?;
        if count < 0 {
            break;
        }
        if count == 0 {
            continue;
        }
        let mut chunk = vec![0i8; count as usize];
        env.get_byte_array_region(&buffer, 0, &mut chunk).map_err(|error| error.to_string())?;
        out.extend(chunk.into_iter().map(|byte| byte as u8));
    }
    Ok(out)
}

fn byte_array(env: &jni::JNIEnv<'_>, object: JObject<'_>) -> Result<Vec<u8>, String> {
    let array = jni::objects::JByteArray::from(object);
    env.convert_byte_array(&array).map_err(|error| error.to_string())
}

fn with_env<T>(app: &AndroidApp, body: impl FnOnce(&mut jni::JNIEnv<'_>) -> Result<T, String>) -> Result<T, String> {
    let vm = unsafe { JavaVM::from_raw(app.vm_as_ptr().cast()) }.map_err(|error| error.to_string())?;
    let mut guard = vm.attach_current_thread().map_err(|error| error.to_string())?;
    body(&mut guard)
}
