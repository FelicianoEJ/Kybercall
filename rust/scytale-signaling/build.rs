fn main() -> Result<(), Box<dyn std::error::Error>> {
    prost_build::compile_protos(&["proto/scytale.proto"], &["proto"])?;
    println!("cargo:rerun-if-changed=proto/scytale.proto");
    Ok(())
}
