use super::{compress_image_lossless, create_unique_temp_file, PageArchiveInput};
use std::fs;
use std::io::{BufWriter, Cursor, Write};
use std::path::Path;
use zip::write::SimpleFileOptions;
use zip::ZipWriter;

fn write_page_archive_into<W: Write + std::io::Seek>(
    writer: W,
    input: PageArchiveInput,
) -> zip::result::ZipResult<()> {
    let mut html_out = input.html_snapshot;
    let mut zip = ZipWriter::new(writer);
    let options = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

    let mut asset_entries = Vec::new();
    let mut used_paths = std::collections::HashSet::new();
    for asset in input.images {
        let compressed = compress_image_lossless(&asset.data);
        let ext = match compressed.mime_type.as_str() {
            "image/webp" => "webp",
            "image/png" => "png",
            "image/jpeg" => "jpg",
            "image/gif" => "gif",
            _ => "bin",
        };
        let cleaned_name: String = asset
            .filename
            .replace("..", "")
            .chars()
            .filter(|c| !c.is_control())
            .map(|c| match c {
                '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|' => '_',
                other => other,
            })
            .collect();
        let trimmed_name = cleaned_name.trim_matches(|c: char| c == '.' || c.is_whitespace());
        let safe_name = if trimmed_name.is_empty() {
            "asset"
        } else {
            trimmed_name
        };
        let mut entry_path = format!("assets/{safe_name}.{ext}");
        let mut suffix = 2u32;
        while !used_paths.insert(entry_path.clone()) {
            entry_path = format!("assets/{safe_name}_{suffix}.{ext}");
            suffix += 1;
        }
        let token_placeholder = format!("assets/{safe_name}.asset");
        if html_out.contains(&token_placeholder) {
            html_out = html_out.replacen(&token_placeholder, &entry_path, 1);
        }
        let quoted_placeholder = format!("assets/{safe_name}\"");
        if html_out.contains(&quoted_placeholder) {
            html_out = html_out.replacen(&quoted_placeholder, &format!("{entry_path}\""), 1);
        }
        zip.start_file(&entry_path, options)?;
        zip.write_all(&compressed.bytes)?;
        asset_entries.push(serde_json::json!({
            "path": entry_path,
            "mimeType": compressed.mime_type,
            "originalBytes": compressed.original_bytes,
            "compressedBytes": compressed.compressed_bytes,
            "width": compressed.width,
            "height": compressed.height,
        }));
    }

    zip.start_file("index.html", options)?;
    zip.write_all(html_out.as_bytes())?;

    zip.start_file("styles.css", options)?;
    zip.write_all(input.inline_css.as_bytes())?;

    zip.start_file("state.json", options)?;
    zip.write_all(input.state_json.as_bytes())?;

    let manifest = serde_json::json!({
        "url": input.url,
        "title": input.title,
        "archivedAt": crate::utc_time::now_rfc3339(),
        "assetCount": asset_entries.len(),
        "assets": asset_entries,
        "compression": "lossless-webp-png"
    });
    zip.start_file("manifest.json", options)?;
    zip.write_all(manifest.to_string().as_bytes())?;

    zip.finish()?;
    Ok(())
}

/// Saves full web page (HTML + styles + live state JSON + losslessly pre-compressed images) into a ZIP archive.
pub fn archive_page_to_zip(input: PageArchiveInput) -> Vec<u8> {
    let mut buffer = Cursor::new(Vec::new());
    if write_page_archive_into(&mut buffer, input).is_err() {
        return Vec::new();
    }
    buffer.into_inner()
}

/// Streams a full web page ZIP archive directly to a disk file without holding an extra JVM byte[] copy.
pub fn archive_page_to_zip_file(input: PageArchiveInput, out_path: &Path) -> Result<u64, String> {
    if let Some(parent) = out_path.parent().filter(|p| !p.as_os_str().is_empty()) {
        fs::create_dir_all(parent).map_err(|e| format!("create_dir_all failed: {e}"))?;
    }
    let (tmp_path, file) = create_unique_temp_file(out_path, "archive")
        .map_err(|e| format!("create tmp archive failed: {e}"))?;

    let write_result: Result<u64, String> = (|| {
        let mut writer = BufWriter::new(file);
        write_page_archive_into(&mut writer, input)
            .map_err(|e| format!("zip write failed: {e}"))?;
        writer.flush().map_err(|e| format!("flush tmp archive failed: {e}"))?;
        let raw_file = writer
            .into_inner()
            .map_err(|e| format!("into_inner failed: {e}"))?;
        raw_file
            .sync_all()
            .map_err(|e| format!("sync tmp archive failed: {e}"))?;
        let written_len = raw_file
            .metadata()
            .map_err(|e| format!("metadata failed: {e}"))?
            .len();
        drop(raw_file);
        fs::rename(&tmp_path, out_path).map_err(|e| format!("rename archive failed: {e}"))?;
        Ok(written_len)
    })();

    if write_result.is_err() {
        let _ = fs::remove_file(&tmp_path);
    }
    write_result
}
