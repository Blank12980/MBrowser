use crate::translation_core::partition_window;
use serde::Deserialize;
use std::collections::HashMap;

#[derive(Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
enum SourceKind {
    Dom,
    Pdf,
    Raster,
    Epub,
    Docx,
    Selection,
}

#[derive(Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
struct SourceRef {
    document_id: String,
    page_id: String,
    kind: SourceKind,
    locator: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LocalBlock {
    id: String,
    source: SourceRef,
    image_group: Option<String>,
    region: Option<Region>,
    part_sizes: Vec<i64>,
}

#[derive(Deserialize)]
struct Region {
    left: f32,
    top: f32,
    right: f32,
    bottom: f32,
}

impl Region {
    fn is_valid(&self) -> bool {
        self.left >= 0.0
            && self.top >= 0.0
            && self.left < self.right
            && self.top < self.bottom
            && self.right <= 1.0
            && self.bottom <= 1.0
    }
}

/// Plans a single document window. Local source bindings never become part of an HTTP request.
pub(crate) fn plan(payload: &str, budget: i64, max_items: usize) -> Option<Vec<i32>> {
    let blocks: Vec<LocalBlock> = serde_json::from_str(payload).ok()?;
    let mut ids = HashMap::new();
    let mut image_sources = HashMap::new();
    let mut costs = Vec::new();
    let window = blocks
        .first()
        .map(|block| (&block.source.document_id, &block.source.page_id));
    for block in &blocks {
        let source = &block.source;
        if block.id.is_empty()
            || source.document_id.is_empty()
            || source.page_id.is_empty()
            || source.locator.is_empty()
            || window != Some((&source.document_id, &source.page_id))
            || block
                .region
                .as_ref()
                .is_some_and(|region| !region.is_valid())
            || ids.insert(&block.id, source).is_some()
        {
            return None;
        }
        if let Some(group) = &block.image_group {
            if group.is_empty() || source.kind != SourceKind::Raster {
                return None;
            }
            if let Some(previous) = image_sources.insert(group, source) {
                if previous.locator != source.locator {
                    return None;
                }
            }
        }
        if block.part_sizes.is_empty() {
            return None;
        }
        costs.extend(&block.part_sizes);
    }
    partition_window(&costs, budget, max_items)
}

#[cfg(test)]
mod tests {
    use super::plan;
    use serde_json::json;

    #[test]
    fn validates_window_source_and_geometry_before_partitioning() {
        let a = json!({"id":"text","source":{"documentId":"d","pageId":"p","kind":"dom","locator":"node"},
            "imageGroup":null,"region":null,"partSizes":[3,2]});
        let b = json!({"id":"ocr","source":{"documentId":"d","pageId":"p","kind":"raster","locator":"image-1"},
            "imageGroup":"image-1","region":{"left":0.1,"top":0.1,"right":0.9,"bottom":0.9},"partSizes":[4]});
        assert_eq!(
            plan(&json!([a.clone(), b.clone()]).to_string(), 5, 3),
            Some(vec![2, 3])
        );
        assert!(plan(&json!([a.clone(), a.clone()]).to_string(), 10, 4).is_none());
        let mut other_page = b.clone();
        other_page["source"]["pageId"] = json!("next");
        assert!(plan(&json!([a, other_page]).to_string(), 10, 4).is_none());
        let mut invalid = b.clone();
        invalid["region"]["right"] = json!(1.1);
        assert!(plan(&json!([invalid]).to_string(), 10, 4).is_none());
        let mut zero_area = b.clone();
        zero_area["region"] = json!({"left":0.5,"top":0.5,"right":0.5,"bottom":0.9});
        assert!(plan(&json!([zero_area]).to_string(), 10, 4).is_none());
        let mut empty_parts = b;
        empty_parts["partSizes"] = json!([]);
        assert!(plan(&json!([empty_parts]).to_string(), 10, 4).is_none());
    }

    #[test]
    fn rejects_invalid_json_empty_ids_and_inconsistent_image_groups() {
        assert!(plan("{not-json", 10, 4).is_none());
        let empty_id = json!([{"id":"","source":{"documentId":"d","pageId":"p","kind":"dom","locator":"l"},
            "imageGroup":null,"region":null,"partSizes":[1]}]);
        assert!(plan(&empty_id.to_string(), 10, 4).is_none());
        let non_raster_group = json!([{"id":"a","source":{"documentId":"d","pageId":"p","kind":"pdf","locator":"l"},
            "imageGroup":"g1","region":null,"partSizes":[1]}]);
        assert!(plan(&non_raster_group.to_string(), 10, 4).is_none());
        let mismatch_locator = json!([
            {"id":"a","source":{"documentId":"d","pageId":"p","kind":"raster","locator":"img-1"},
             "imageGroup":"g1","region":null,"partSizes":[1]},
            {"id":"b","source":{"documentId":"d","pageId":"p","kind":"raster","locator":"img-2"},
             "imageGroup":"g1","region":null,"partSizes":[1]}
        ]);
        assert!(plan(&mismatch_locator.to_string(), 10, 4).is_none());
    }
}
