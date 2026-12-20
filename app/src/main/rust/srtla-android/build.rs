fn main() {
    println!("cargo:rustc-link-lib=android");
    println!("cargo:rustc-cdylib-link-arg=-Wl,-soname,libsrtla_android.so");
}
