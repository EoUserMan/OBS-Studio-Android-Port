use std::collections::BTreeMap;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct SceneId(pub u64);

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct SourceId(pub u64);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceKind {
    ScreenCapture,
    Camera,
    Image,
    Video,
    Text,
    AudioInput,
    AudioOutput,
    Browser,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Source {
    pub id: SourceId,
    pub name: String,
    pub kind: SourceKind,
    pub enabled: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SceneItem {
    pub source_id: SourceId,
    pub visible: bool,
    pub z_order: i32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Scene {
    pub id: SceneId,
    pub name: String,
    pub items: Vec<SceneItem>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SceneError {
    EmptyName,
    DuplicateId,
    SourceNotFound,
    SceneNotFound,
}

#[derive(Debug, Default)]
pub struct SceneCollection {
    scenes: BTreeMap<SceneId, Scene>,
    sources: BTreeMap<SourceId, Source>,
}

impl SceneCollection {
    pub fn add_source(&mut self, source: Source) -> Result<(), SceneError> {
        if source.name.trim().is_empty() { return Err(SceneError::EmptyName); }
        if self.sources.contains_key(&source.id) { return Err(SceneError::DuplicateId); }
        self.sources.insert(source.id, source);
        Ok(())
    }

    pub fn add_scene(&mut self, scene: Scene) -> Result<(), SceneError> {
        if scene.name.trim().is_empty() { return Err(SceneError::EmptyName); }
        if self.scenes.contains_key(&scene.id) { return Err(SceneError::DuplicateId); }
        if scene.items.iter().any(|item| !self.sources.contains_key(&item.source_id)) {
            return Err(SceneError::SourceNotFound);
        }
        self.scenes.insert(scene.id, scene);
        Ok(())
    }

    pub fn scene(&self, id: SceneId) -> Result<&Scene, SceneError> {
        self.scenes.get(&id).ok_or(SceneError::SceneNotFound)
    }

    pub fn source(&self, id: SourceId) -> Option<&Source> {
        self.sources.get(&id)
    }

    pub fn visible_items(&self, id: SceneId) -> Result<Vec<&SceneItem>, SceneError> {
        let scene = self.scene(id)?;
        let mut items: Vec<_> = scene.items.iter().filter(|item| {
            item.visible && self.sources.get(&item.source_id).is_some_and(|source| source.enabled)
        }).collect();
        items.sort_by_key(|item| item.z_order);
        Ok(items)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scene_only_returns_visible_enabled_sources_in_order() {
        let mut collection = SceneCollection::default();
        collection.add_source(Source { id: SourceId(1), name: "Tela".into(), kind: SourceKind::ScreenCapture, enabled: true }).unwrap();
        collection.add_source(Source { id: SourceId(2), name: "Camera".into(), kind: SourceKind::Camera, enabled: false }).unwrap();
        collection.add_scene(Scene { id: SceneId(1), name: "Principal".into(), items: vec![
            SceneItem { source_id: SourceId(2), visible: true, z_order: 0 },
            SceneItem { source_id: SourceId(1), visible: true, z_order: 1 },
        ]}).unwrap();
        let items = collection.visible_items(SceneId(1)).unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].source_id, SourceId(1));
    }
}
