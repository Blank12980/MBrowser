use super::{create_unique_temp_file, PersistedCacheEntry, SiteStorageUsage, TMP_FILE_SEQ};
use lru::LruCache;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::sync::atomic::Ordering;

/// Disk-backed cache with separate accounting for the resident hot set.
pub struct SitePartitionedCache {
    max_bytes: u64,
    per_site_quota_bytes: u64,
    total_bytes: u64,
    resident_bytes: u64,
    pub(super) lru: LruCache<String, Vec<u8>>,
    pub(super) host_totals: HashMap<String, (u64, u32)>,
    // Reading metadata uses peek: only writes change the FIFO order of live keys.
    pub(super) entries: LruCache<String, PersistedCacheEntry>,
    next_write_seq: u64,
    stats_json: Option<String>,
    disk_dir: Option<PathBuf>,
}

impl SitePartitionedCache {
    const RAM_BUDGET: u64 = 16 * 1024 * 1024;

    fn normalize_host(host: &str) -> String {
        let trimmed = host.trim().to_ascii_lowercase();
        if trimmed.is_empty() {
            "global".to_string()
        } else {
            trimmed
        }
    }

    pub(super) fn composite_key(host: &str, key: &str) -> String {
        format!("{}:{}:{}", host.len(), host, key)
    }

    pub fn new(max_bytes: u64, per_site_quota_bytes: u64, disk_dir: Option<PathBuf>) -> Self {
        let disk_dir = disk_dir.and_then(|dir| match fs::create_dir_all(&dir) {
            Ok(()) => Some(dir),
            Err(err) => {
                eprintln!("Site cache directory unavailable ({}): {err}", dir.display());
                None
            }
        });
        let mut cache = Self {
            max_bytes,
            per_site_quota_bytes,
            total_bytes: 0,
            resident_bytes: 0,
            lru: LruCache::unbounded(),
            host_totals: HashMap::new(),
            entries: LruCache::unbounded(),
            next_write_seq: 1,
            stats_json: None,
            disk_dir,
        };
        cache.load_entries();
        cache.update_budgets(max_bytes, per_site_quota_bytes);
        cache
    }

    fn load_entries(&mut self) {
        let Some(dir) = self.disk_dir.clone() else {
            return;
        };
        if let Ok(files) = fs::read_dir(&dir) {
            for file in files.flatten() {
                let path = file.path();
                if path.extension().and_then(|s| s.to_str()) != Some("entry") {
                    continue;
                }
                let entry = fs::read(&path)
                    .ok()
                    .and_then(|raw| serde_json::from_slice::<PersistedCacheEntry>(&raw).ok());
                if let Some(entry) = entry.filter(|e| {
                    path == dir.join(&e.filename).with_extension("entry") && self.valid_disk_entry(e)
                }) {
                    self.insert_entry(entry);
                } else {
                    let _ = fs::remove_file(path);
                }
            }
        }

        // Migrate existing caches. Keep the old index until every live entry has metadata.
        let legacy_path = dir.join("index.json");
        if let Ok(raw) = fs::read(&legacy_path) {
            if let Ok(legacy) = serde_json::from_slice::<Vec<PersistedCacheEntry>>(&raw) {
                let mut migrated = true;
                for entry in legacy {
                    if !self.entries.contains(&entry.composite) && self.valid_disk_entry(&entry) {
                        if self.write_metadata(&entry) {
                            self.insert_entry(entry);
                        } else {
                            migrated = false;
                        }
                    }
                }
                if migrated {
                    let _ = fs::remove_file(legacy_path);
                }
            }
        }

        // Interrupted writes can leave a temporary file or a payload without metadata.
        if let Ok(files) = fs::read_dir(&dir) {
            let live: std::collections::HashSet<_> =
                self.entries.iter().map(|(_, e)| e.filename.as_str()).collect();
            for file in files.flatten() {
                let name = file.file_name();
                let Some(name) = name.to_str() else { continue };
                if name.ends_with(".tmp") || (name.ends_with(".bin") && !live.contains(name)) {
                    let _ = fs::remove_file(file.path());
                }
            }
        }
        self.next_write_seq = self
            .entries
            .iter()
            .map(|(_, e)| e.write_seq)
            .max()
            .unwrap_or(0)
            .saturating_add(1)
            .max(1);
        // Directory iteration order is unspecified. Restore FIFO once at startup.
        let mut sorted: Vec<_> = self
            .entries
            .iter()
            .map(|(key, e)| (e.created_at_ms, e.write_seq, key.clone()))
            .collect();
        sorted.sort_unstable();
        for (_, _, key) in sorted {
            self.entries.promote(&key);
        }
    }

    fn valid_disk_entry(&self, entry: &PersistedCacheEntry) -> bool {
        self.disk_dir.as_ref().is_some_and(|dir| {
            entry.filename == Self::disk_filename_for(&entry.composite)
                && fs::metadata(dir.join(&entry.filename))
                    .is_ok_and(|file| file.is_file() && file.len() == entry.bytes)
        })
    }

    pub(super) fn write_metadata(&self, entry: &PersistedCacheEntry) -> bool {
        let Some(dir) = &self.disk_dir else {
            return true;
        };
        let path = dir.join(&entry.filename).with_extension("entry");
        serde_json::to_vec(entry).is_ok_and(|bytes| Self::write_atomic(path, &bytes))
    }

    fn write_atomic(path: PathBuf, bytes: &[u8]) -> bool {
        let Ok((temporary, mut file)) = create_unique_temp_file(&path, "cache") else {
            return false;
        };
        let result = file
            .write_all(bytes)
            .and_then(|()| file.sync_all())
            .and_then(|()| {
                drop(file);
                fs::rename(&temporary, &path)
            });
        if result.is_err() {
            let _ = fs::remove_file(&temporary);
        }
        result.is_ok()
    }

    pub fn update_budgets(&mut self, max_bytes: u64, per_site_quota_bytes: u64) {
        self.max_bytes = if self.disk_dir.is_some() {
            max_bytes
        } else {
            max_bytes.min(Self::RAM_BUDGET)
        };
        self.per_site_quota_bytes = per_site_quota_bytes;
        for host in self.host_totals.keys().cloned().collect::<Vec<_>>() {
            self.evict_until_fit(Some(&host), 0, self.per_site_quota_bytes);
        }
        self.evict_until_fit(None, 0, self.max_bytes);
        self.trim_resident(0);
    }

    pub(super) fn disk_filename_for(composite: &str) -> String {
        format!("{:x}.bin", Sha256::digest(composite.as_bytes()))
    }

    pub(super) fn insert_entry(&mut self, entry: PersistedCacheEntry) {
        self.stats_json = None;
        self.total_bytes += entry.bytes;
        let totals = self.host_totals.entry(entry.host.clone()).or_default();
        totals.0 += entry.bytes;
        totals.1 += 1;
        self.entries.put(entry.composite.clone(), entry);
    }

    pub(super) fn remove_entry(&mut self, key: &str, delete_files: bool) {
        if let Some(payload) = self.lru.pop(key) {
            self.resident_bytes -= payload.len() as u64;
        }
        if let Some(entry) = self.entries.pop(key) {
            self.stats_json = None;
            self.total_bytes -= entry.bytes;
            if let Some(totals) = self.host_totals.get_mut(&entry.host) {
                totals.0 -= entry.bytes;
                totals.1 -= 1;
                if totals.1 == 0 {
                    self.host_totals.remove(&entry.host);
                }
            }
            if let Some(dir) = self.disk_dir.as_ref().filter(|_| delete_files) {
                let path = dir.join(entry.filename);
                let _ = fs::remove_file(&path);
                let _ = fs::remove_file(path.with_extension("entry"));
            }
        }
    }

    fn evict_until_fit(&mut self, host: Option<&str>, incoming: u64, limit: u64) {
        let usage = |cache: &Self| host.map_or(cache.total_bytes, |name| cache.site_bytes(name));
        if usage(self).saturating_add(incoming) <= limit {
            return;
        }
        if let Some(target_host) = host {
            let mut needed = usage(self).saturating_add(incoming).saturating_sub(limit);
            let mut victims = Vec::new();
            for (key, entry) in self.entries.iter().rev() {
                if entry.host == target_host {
                    victims.push(key.clone());
                    needed = needed.saturating_sub(entry.bytes);
                    if needed == 0 {
                        break;
                    }
                }
            }
            for key in victims {
                self.remove_entry(&key, true);
            }
            return;
        }

        while self.total_bytes.saturating_add(incoming) > limit {
            let Some((key, _)) = self.entries.peek_lru() else { break };
            self.remove_entry(&key.clone(), true);
        }
    }

    fn trim_resident(&mut self, incoming: u64) {
        let limit = Self::RAM_BUDGET.min(self.max_bytes);
        while self.resident_bytes.saturating_add(incoming) > limit
            || (incoming != 0 && self.lru.len() >= 8192)
        {
            let Some((key, payload)) = self.lru.pop_lru() else {
                break;
            };
            self.resident_bytes -= payload.len() as u64;
            if self.disk_dir.is_none() {
                self.remove_entry(&key, false);
            }
        }
    }

    fn keep_resident(&mut self, key: String, payload: Vec<u8>) {
        let size = payload.len() as u64;
        self.trim_resident(size);
        self.resident_bytes += size;
        self.lru.put(key, payload);
    }

    pub fn put(&mut self, host: &str, key: &str, kind: &str, payload: Vec<u8>) {
        let host = Self::normalize_host(host);
        let bytes = payload.len() as u64;
        if bytes == 0 || bytes > self.max_bytes || bytes > self.per_site_quota_bytes {
            return;
        }
        let composite = Self::composite_key(&host, key);
        let write_seq = self.next_write_seq;
        self.next_write_seq = self.next_write_seq.saturating_add(1);
        let entry = PersistedCacheEntry {
            host: host.clone(),
            kind: kind.to_owned(),
            filename: Self::disk_filename_for(&composite),
            composite: composite.clone(),
            bytes,
            created_at_ms: crate::utc_time::now_millis(),
            write_seq,
        };
        if let Some(dir) = &self.disk_dir {
            let path = dir.join(&entry.filename);
            let meta_path = path.with_extension("entry");
            let Ok(meta_bytes) = serde_json::to_vec(&entry) else {
                return;
            };
            let Ok((payload_tmp, mut pf)) = create_unique_temp_file(&path, "bin") else {
                return;
            };
            if pf.write_all(&payload).and_then(|()| pf.sync_all()).is_err() {
                drop(pf);
                let _ = fs::remove_file(&payload_tmp);
                return;
            }
            drop(pf);
            let Ok((meta_tmp, mut mf)) = create_unique_temp_file(&meta_path, "entry") else {
                let _ = fs::remove_file(&payload_tmp);
                return;
            };
            if mf.write_all(&meta_bytes).and_then(|()| mf.sync_all()).is_err() {
                drop(mf);
                let _ = fs::remove_file(&payload_tmp);
                let _ = fs::remove_file(&meta_tmp);
                return;
            }
            drop(mf);
            let had_existing = path.exists();
            let backup_path = if had_existing {
                let bak = dir.join(format!(
                    "{}.bak.{}.{}",
                    entry.filename,
                    std::process::id(),
                    TMP_FILE_SEQ.fetch_add(1, Ordering::Relaxed)
                ));
                if fs::rename(&path, &bak).is_ok() {
                    Some(bak)
                } else {
                    let _ = fs::remove_file(&payload_tmp);
                    let _ = fs::remove_file(&meta_tmp);
                    return;
                }
            } else {
                None
            };
            if fs::rename(&payload_tmp, &path).is_err() {
                if let Some(bak) = backup_path {
                    let _ = fs::rename(&bak, &path);
                }
                let _ = fs::remove_file(&payload_tmp);
                let _ = fs::remove_file(&meta_tmp);
                return;
            }
            if fs::rename(&meta_tmp, &meta_path).is_err() {
                if let Some(bak) = backup_path {
                    let _ = fs::rename(&bak, &path);
                } else {
                    let _ = fs::remove_file(&path);
                }
                let _ = fs::remove_file(&meta_tmp);
                return;
            }
            if let Some(bak) = backup_path {
                let _ = fs::remove_file(bak);
            }
        }
        self.remove_entry(&composite, false);
        self.evict_until_fit(Some(&host), bytes, self.per_site_quota_bytes);
        self.evict_until_fit(None, bytes, self.max_bytes);
        self.insert_entry(entry);
        if bytes <= Self::RAM_BUDGET {
            self.keep_resident(composite, payload);
        }
    }

    pub fn get(&mut self, host: &str, key: &str, max_age_ms: Option<i64>) -> Option<Vec<u8>> {
        let host = Self::normalize_host(host);
        let composite = Self::composite_key(&host, key);
        let meta = self.entries.peek(&composite)?;
        let now = crate::utc_time::now_millis();
        if max_age_ms.is_some_and(|ttl| {
            ttl < 0 || now < meta.created_at_ms || now.saturating_sub(meta.created_at_ms) > ttl
        }) {
            self.remove_entry(&composite, true);
            return None;
        }
        if let Some(payload) = self.lru.get(&composite) {
            return Some(payload.clone());
        }
        let path = self.disk_dir.as_ref()?.join(&meta.filename);
        match fs::read(path) {
            Ok(payload) if payload.len() as u64 == meta.bytes => {
                if meta.bytes <= Self::RAM_BUDGET {
                    self.keep_resident(composite, payload.clone());
                }
                Some(payload)
            }
            _ => {
                self.remove_entry(&composite, true);
                None
            }
        }
    }

    pub fn site_bytes(&self, host: &str) -> u64 {
        let host = Self::normalize_host(host);
        self.host_totals.get(&host).map_or(0, |totals| totals.0)
    }

    pub fn list_site_usage(&self) -> Vec<SiteStorageUsage> {
        let mut list: Vec<_> = self
            .host_totals
            .iter()
            .map(|(host, (bytes, count))| SiteStorageUsage {
                host: host.clone(),
                cache_bytes: *bytes,
                entry_count: *count,
            })
            .collect();
        list.sort_by_key(|usage| std::cmp::Reverse(usage.cache_bytes));
        list
    }

    pub fn clear_site(&mut self, host: &str) {
        let host = Self::normalize_host(host);
        let keys: Vec<_> = self
            .entries
            .iter()
            .filter(|(_, e)| e.host == host)
            .map(|(key, _)| key.clone())
            .collect();
        for key in keys {
            self.remove_entry(&key, true);
        }
    }

    pub fn clear_all(&mut self) {
        while let Some((key, _)) = self.entries.peek_lru() {
            self.remove_entry(&key.clone(), true);
        }
    }

    pub fn total_bytes(&self) -> u64 {
        self.total_bytes
    }

    pub fn entry_count(&self) -> usize {
        self.entries.len()
    }

    pub fn kinds_summary(&self) -> HashMap<String, u64> {
        let mut map = HashMap::new();
        for (_, entry) in self.entries.iter() {
            *map.entry(entry.kind.clone()).or_insert(0) += entry.bytes;
        }
        map
    }

    pub(crate) fn stats_json(&mut self) -> String {
        if let Some(snapshot) = &self.stats_json {
            return snapshot.clone();
        }
        let snapshot = serde_json::json!({
            "totalBytes": self.total_bytes(),
            "entryCount": self.entry_count(),
            "sites": self.list_site_usage(),
            "kinds": self.kinds_summary(),
        })
        .to_string();
        // Keep only small reports between reads. Each mutation invalidates the snapshot.
        if snapshot.len() <= 256 * 1024 {
            self.stats_json = Some(snapshot.clone());
        }
        snapshot
    }
}

