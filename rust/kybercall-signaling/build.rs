fn main() -> Result<(), Box<dyn std::error::Error>> {
    prost_build::compile_protos(&["proto/kybercall.proto"], &["proto"])?;
    println!("cargo:rerun-if-changed=proto/kybercall.proto");
    Ok(())
}
