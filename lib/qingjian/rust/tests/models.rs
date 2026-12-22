// SPDX-License-Identifier: GPL-3.0-or-later
use std::fs;
use std::path::{Path, PathBuf};
use std::thread;
use std::time::{Duration, Instant};

use qingjian_bridge::Bridge;
use qingjian_platform::{LocalModel, LocalModelConfig, ZhiyiTier};
use serde_json::{Value, json};

const TIAN: &str = "tian";
const LONG_INPUT: &str = "zheduanhuashiyouyigexiaomoxingshengchengde";
const CONTEXTS: [&str; 5] = ["", "这个苹果很", "苹果真", "苹果真的很", "苹果真甜"];
const DEFAULT_TIAN: &str = "天";
const REORDERED_TIAN: &str = "甜";
const LOAD_TIMEOUT: Duration = Duration::from_secs(60);
const RESCORE_TIMEOUT: Duration = Duration::from_secs(90);
const NO_PARTICIPATION_SETTLE: Duration = Duration::from_millis(500);

fn resources() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../../lib/qingjian/data")
}

fn model_root() -> PathBuf {
    std::env::var_os("QINGJIAN_TEST_MODEL_ROOT")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("/tmp/qj-models"))
}

fn key(character: &str, virtual_key: u32) -> Value {
    json!({
        "LinuxEvent": {
            "session": 1,
            "event": {
                "Key": {
                    "event": {
                        "virtual_key": virtual_key,
                        "character": character,
                        "modifiers": {
                            "ctrl": false, "shift": false, "alt": false, "win": false,
                            "caps": false, "english_mode": false
                        }
                    },
                    "release": false,
                    "selection_supported": true
                }
            }
        }
    })
}

fn key_with_before(character: &str, virtual_key: u32, before: &str) -> Value {
    json!({
        "LinuxEvent": {
            "session": 1,
            "event": {
                "Key": {
                    "event": {
                        "virtual_key": virtual_key,
                        "character": character,
                        "modifiers": {
                            "ctrl": false, "shift": false, "alt": false, "win": false,
                            "caps": false, "english_mode": false
                        }
                    },
                    "release": false,
                    "selection_supported": true,
                    "surrounding": {"before": before, "after": ""}
                }
            }
        }
    })
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum ModelKind {
    Off,
    Zhiyi,
    Tongbian,
}

#[derive(Clone, Debug)]
struct ModelSpec {
    tag: &'static str,
    kind: ModelKind,
    config: LocalModelConfig,
}

impl ModelSpec {
    fn from_config(tag: &'static str, config: LocalModelConfig) -> Self {
        let kind = if !config.enabled {
            ModelKind::Off
        } else {
            match config.name {
                LocalModel::Zhiyi => ModelKind::Zhiyi,
                LocalModel::Tongbian => ModelKind::Tongbian,
            }
        };
        Self { tag, kind, config }
    }
}

fn model_specs() -> Vec<ModelSpec> {
    let zhiyi = |tag: &'static str, id: &str, tier: ZhiyiTier| {
        ModelSpec::from_config(
            tag,
            LocalModelConfig {
                enabled: true,
                name: LocalModel::Zhiyi,
                zhiyi_model: id.to_owned(),
                zhiyi_tier: tier,
                ..LocalModelConfig::default()
            },
        )
    };
    vec![
        ModelSpec::from_config(
            "off",
            LocalModelConfig {
                enabled: false,
                ..LocalModelConfig::default()
            },
        ),
        zhiyi("zhiyi-feather", "zhiyi-feather", ZhiyiTier::Saver),
        zhiyi("zhiyi-flash", "zhiyi-flash", ZhiyiTier::Balanced),
        zhiyi("zhiyi-pumpkin", "zhiyi-pumpkin", ZhiyiTier::Accurate),
        ModelSpec::from_config(
            "tongbian",
            LocalModelConfig {
                enabled: true,
                name: LocalModel::Tongbian,
                ..LocalModelConfig::default()
            },
        ),
    ]
}

fn require_file(path: &Path, description: &str) {
    assert!(
        path.is_file(),
        "missing {description} at {}; set QINGJIAN_TEST_MODEL_ROOT to a fixture root containing \
         downloads/models/ and prepare lib/qingjian/data with tools/fetch-qingjian-data.sh",
        path.display()
    );
}

fn require_spec_resources(spec: &ModelSpec) {
    let base = resources();
    require_file(&base.join("dict.qj"), "dictionary");
    let language_model_present = ["zhangju-lite.qjm", "zhangju-full.qjm"]
        .iter()
        .any(|name| base.join(name).is_file());
    assert!(
        language_model_present,
        "missing bundled language model zhangju-lite.qjm/zhangju-full.qjm in {}; \
         prepare lib/qingjian/data with tools/fetch-qingjian-data.sh",
        base.display()
    );
    let models = model_root().join("downloads/models");
    assert!(
        models.is_dir(),
        "missing model fixture directory {}; set QINGJIAN_TEST_MODEL_ROOT to a root containing \
         downloads/models/ (see tools/fetch-qingjian-data.sh and the model download list)",
        models.display()
    );
    match spec.kind {
        ModelKind::Off => {}
        ModelKind::Zhiyi => {
            let dir = models.join(&spec.config.zhiyi_model);
            for file in [
                "model.safetensors",
                "config.json",
                "tokenizer.json",
                "unified_vocab.json",
            ] {
                require_file(&dir.join(file), &format!("{} model file {file}", spec.tag));
            }
        }
        ModelKind::Tongbian => {
            let dir = models.join("hanzhang-tongbian");
            assert!(
                dir.is_dir(),
                "missing Tongbian model directory {}; set QINGJIAN_TEST_MODEL_ROOT to a root \
                 containing downloads/models/",
                dir.display()
            );
            let has_qjm = fs::read_dir(&dir).is_ok_and(|entries| {
                entries.flatten().any(|entry| {
                    let path = entry.path();
                    path.is_file() && path.extension().and_then(|ext| ext.to_str()) == Some("qjm")
                })
            });
            assert!(
                has_qjm,
                "missing Tongbian .qjm weights in {}; the model fixture is incomplete",
                dir.display()
            );
        }
    }
}

fn isolated_user() -> tempfile::TempDir {
    let user = tempfile::tempdir().expect("create isolated user directory");
    let downloads = user.path().join("downloads");
    fs::create_dir_all(&downloads).expect("create isolated downloads directory");
    let source = model_root().join("downloads/models");
    let target = downloads.join("models");
    #[cfg(unix)]
    std::os::unix::fs::symlink(&source, &target).unwrap_or_else(|error| {
        panic!(
            "link model fixture {} -> {}: {error}",
            target.display(),
            source.display()
        )
    });
    #[cfg(windows)]
    std::os::windows::fs::symlink_dir(&source, &target).unwrap_or_else(|error| {
        panic!(
            "link model fixture {} -> {}: {error}",
            target.display(),
            source.display()
        )
    });
    #[cfg(not(any(unix, windows)))]
    panic!(
        "isolated model fixture requires symlink support for {}",
        target.display()
    );
    user
}

struct RunningBridge {
    bridge: Bridge,
    _user: tempfile::TempDir,
}

fn open_bridge(spec: &ModelSpec) -> RunningBridge {
    require_spec_resources(spec);
    let user = isolated_user();
    let base = resources();
    let mut bridge = Bridge::new(
        &base.join("dict.qj"),
        user.path(),
        Some(&base),
        spec.config.clone(),
    )
    .unwrap_or_else(|error| panic!("{}: bridge failed: {error}", spec.tag));
    let opened = bridge
        .request(json!({"OpenSession": {"session": 1, "app": "smoke", "protocol": 11}}))
        .expect("open");
    assert_eq!(opened["Update"]["session"], 1, "{}: open session", spec.tag);
    bridge
        .request(json!({
            "LinuxHello": {"version": 3, "session": 1, "generation": 1, "context": "smoke-context"}
        }))
        .expect("hello");
    bridge
        .request(json!({
            "LinuxEvent": {
                "session": 1,
                "event": {"Capabilities": {"sensitive": false, "password": false, "disabled": false}}
            }
        }))
        .expect("capabilities");
    wait_for_model(&mut bridge, spec);
    RunningBridge {
        bridge,
        _user: user,
    }
}

fn wait_for_model(bridge: &mut Bridge, spec: &ModelSpec) {
    let started = Instant::now();
    let mut status = bridge.model_status();
    match spec.kind {
        ModelKind::Off => {
            assert_eq!(
                status["enabled"], false,
                "{}: disabled model status: {status}",
                spec.tag
            );
            assert_eq!(
                status["sentence_loaded"], false,
                "{}: disabled model loaded sentence scorer: {status}",
                spec.tag
            );
            assert_eq!(
                status["choice_loaded"], false,
                "{}: disabled model loaded choice model: {status}",
                spec.tag
            );
            assert_eq!(
                status["generative"], false,
                "{}: disabled model loaded generative model: {status}",
                spec.tag
            );
        }
        ModelKind::Zhiyi => {
            while started.elapsed() < LOAD_TIMEOUT && status["choice_loaded"] != true {
                thread::sleep(Duration::from_millis(50));
                bridge.tick();
                status = bridge.model_status();
            }
            assert_eq!(status["enabled"], true, "{}: {status}", spec.tag);
            assert_eq!(
                status["name"].as_str(),
                Some("zhiyi"),
                "{}: {status}",
                spec.tag
            );
            assert_eq!(
                status["zhiyi_model"].as_str(),
                Some(spec.config.zhiyi_model.as_str()),
                "{}: {status}",
                spec.tag
            );
            assert_eq!(
                status["zhiyi_tier"].as_str(),
                Some(spec.config.zhiyi_tier.key()),
                "{}: {status}",
                spec.tag
            );
            assert_eq!(
                status["choice_loaded"], true,
                "{}: model did not load: {status}",
                spec.tag
            );
        }
        ModelKind::Tongbian => {
            while started.elapsed() < LOAD_TIMEOUT
                && !(status["sentence_loaded"] == true && status["generative"] == true)
            {
                thread::sleep(Duration::from_millis(50));
                bridge.tick();
                status = bridge.model_status();
            }
            assert_eq!(status["enabled"], true, "{}: {status}", spec.tag);
            assert_eq!(
                status["name"].as_str(),
                Some("tongbian"),
                "{}: {status}",
                spec.tag
            );
            assert_eq!(
                status["sentence_loaded"], true,
                "{}: model did not load: {status}",
                spec.tag
            );
            assert_eq!(
                status["generative"], true,
                "{}: model did not load generative model: {status}",
                spec.tag
            );
        }
    }
}

fn send_keys(bridge: &mut Bridge, input: &str, before: &str) {
    for ch in input.chars() {
        let virtual_key = ch.to_ascii_uppercase() as u32;
        let event = if before.is_empty() {
            key(&ch.to_string(), virtual_key)
        } else {
            key_with_before(&ch.to_string(), virtual_key, before)
        };
        bridge.request(event).expect("key");
    }
}

fn poll_frame(bridge: &mut Bridge) -> Value {
    let update = bridge
        .request(json!({"Poll": {"session": 1}}))
        .expect("poll");
    let frame = update["Update"]["frame"].clone();
    assert!(frame.is_object(), "poll returned no frame: {update}");
    frame
}

fn first_text(frame: &Value) -> String {
    frame["candidates"]["items"][0]["text"]
        .as_str()
        .unwrap_or("")
        .to_owned()
}

fn has_kind(frame: &Value, kind: &str) -> bool {
    frame["candidates"]["items"]
        .as_array()
        .is_some_and(|items| items.iter().any(|item| item["kind"].as_str() == Some(kind)))
}

fn candidate_summary(frame: &Value) -> String {
    let items = frame["candidates"]["items"]
        .as_array()
        .cloned()
        .unwrap_or_default();
    items
        .iter()
        .take(5)
        .map(|item| {
            let text = item["text"].as_str().unwrap_or("?");
            if item["kind"].as_str() == Some("Generated") {
                format!("{text}+")
            } else {
                text.to_owned()
            }
        })
        .collect::<Vec<_>>()
        .join(",")
}

fn inputs_model(spec: &ModelSpec, input: &str) -> bool {
    match spec.kind {
        ModelKind::Off => false,
        // Tongbian generates only when the pinyin reaches MIN_GENERATED_LETTERS (6).
        ModelKind::Tongbian => input.len() >= 6,
        ModelKind::Zhiyi => true,
    }
}

fn wait_for_rescore(bridge: &mut Bridge, spec: &ModelSpec, input: &str, before: &str) -> Value {
    let started = Instant::now();
    loop {
        let frame = poll_frame(bridge);
        if frame["model_rescored"] == true {
            return frame;
        }
        assert!(
            started.elapsed() < RESCORE_TIMEOUT,
            "{}: input {input:?} before {before:?}: model never marked model_rescored within \
             {RESCORE_TIMEOUT:?}: {frame}",
            spec.tag
        );
        thread::sleep(Duration::from_millis(50));
        bridge.tick();
    }
}

fn settle_without_rescore(
    bridge: &mut Bridge,
    spec: &ModelSpec,
    input: &str,
    before: &str,
) -> Value {
    let started = Instant::now();
    let mut frame = poll_frame(bridge);
    loop {
        assert!(
            frame["model_rescored"] != true,
            "{}: input {input:?} before {before:?}: model participated unexpectedly: {frame}",
            spec.tag
        );
        if started.elapsed() >= NO_PARTICIPATION_SETTLE {
            return frame;
        }
        thread::sleep(Duration::from_millis(50));
        bridge.tick();
        frame = poll_frame(bridge);
    }
}

struct CaseResult {
    tag: &'static str,
    before: &'static str,
    initial_first: String,
    final_first: String,
    model_rescored: bool,
    generated: bool,
    final_summary: String,
}

fn run_case(spec: &ModelSpec, input: &'static str, before: &'static str) -> CaseResult {
    let started = Instant::now();
    let mut running = open_bridge(spec);
    let bridge = &mut running.bridge;
    send_keys(bridge, input, before);
    let initial = poll_frame(bridge);
    let initial_first = first_text(&initial);
    assert!(
        !initial_first.is_empty(),
        "{}: no initial candidates for input {input:?} before {before:?}: {initial}",
        spec.tag
    );
    let final_frame = if inputs_model(spec, input) {
        wait_for_rescore(bridge, spec, input, before)
    } else {
        settle_without_rescore(bridge, spec, input, before)
    };
    let final_first = first_text(&final_frame);
    assert!(
        !final_first.is_empty(),
        "{}: no final candidates for input {input:?} before {before:?}: {final_frame}",
        spec.tag
    );
    let model_rescored = final_frame["model_rescored"] == true;
    let generated = has_kind(&final_frame, "Generated");
    let final_summary = candidate_summary(&final_frame);
    let elapsed = started.elapsed();
    eprintln!(
        "{} input={input} before={before:?}: initial={} final={} rescored={} generated={} \
         candidates=[{}] elapsed={:.2}s",
        spec.tag,
        initial_first,
        final_first,
        model_rescored,
        generated,
        final_summary,
        elapsed.as_secs_f64()
    );
    CaseResult {
        tag: spec.tag,
        before,
        initial_first,
        final_first,
        model_rescored,
        generated,
        final_summary,
    }
}

fn assert_tian_row(result: &CaseResult, spec: &ModelSpec) {
    assert_eq!(
        result.initial_first, DEFAULT_TIAN,
        "{}: before {:?}: initial first candidate",
        result.tag, result.before
    );
    match spec.kind {
        ModelKind::Off => {
            assert!(
                !result.model_rescored,
                "{}: off must not mark model_rescored: {}",
                result.tag, result.final_summary
            );
            assert!(
                !result.generated,
                "{}: off must not add Generated candidates: {}",
                result.tag, result.final_summary
            );
            assert_eq!(
                result.final_first, DEFAULT_TIAN,
                "{}: off must keep 天 first for before {:?}",
                result.tag, result.before
            );
        }
        ModelKind::Tongbian => {
            assert!(
                !result.model_rescored,
                "{}: short input must not mark model_rescored: {}",
                result.tag, result.final_summary
            );
            assert!(
                !result.generated,
                "{}: short input must not add Generated candidates: {}",
                result.tag, result.final_summary
            );
            assert_eq!(
                result.final_first, DEFAULT_TIAN,
                "{}: short input must keep 天 first for before {:?}",
                result.tag, result.before
            );
        }
        ModelKind::Zhiyi => {
            assert!(
                result.model_rescored,
                "{}: Zhiyi must mark model_rescored for before {:?}: {}",
                result.tag, result.before, result.final_summary
            );
            assert!(
                !result.generated,
                "{}: Zhiyi is a reranker and must not add Generated candidates: {}",
                result.tag, result.final_summary
            );
            let expected_first = if result.before.is_empty() || result.before == "苹果真" {
                DEFAULT_TIAN
            } else {
                REORDERED_TIAN
            };
            assert_eq!(
                result.final_first, expected_first,
                "{}: final first candidate for before {:?}",
                result.tag, result.before
            );
            if result.before == "苹果真" {
                // The model participates but keeps 天 first. This is a recorded model-quality fact,
                // not a reason to force the expected order to 甜.
                assert_eq!(
                    result.final_first, DEFAULT_TIAN,
                    "{}: 苹果真 must keep 天 first",
                    result.tag
                );
            }
            if result.before == "这个苹果很" {
                assert_eq!(
                    result.final_first, REORDERED_TIAN,
                    "{}: 这个苹果很 must move 甜 to first",
                    result.tag
                );
            }
        }
    }
}

fn assert_long_input_row(result: &CaseResult, spec: &ModelSpec) {
    match spec.kind {
        ModelKind::Off => {
            assert!(
                !result.model_rescored,
                "{}: off must not mark model_rescored: {}",
                result.tag, result.final_summary
            );
            assert!(
                !result.generated,
                "{}: off must not add Generated candidates: {}",
                result.tag, result.final_summary
            );
            assert_eq!(
                result.final_first, result.initial_first,
                "{}: off must not change the first candidate",
                result.tag
            );
        }
        ModelKind::Zhiyi => {
            assert!(
                result.model_rescored,
                "{}: Zhiyi must mark model_rescored on long input: {}",
                result.tag, result.final_summary
            );
            assert!(
                !result.generated,
                "{}: Zhiyi is a reranker and must not add Generated candidates: {}",
                result.tag, result.final_summary
            );
        }
        ModelKind::Tongbian => {
            assert!(
                result.model_rescored,
                "{}: Tongbian must mark model_rescored on long input: {}",
                result.tag, result.final_summary
            );
            assert!(
                result.generated,
                "{}: Tongbian long input must produce a Generated candidate: {}",
                result.tag, result.final_summary
            );
        }
    }
    assert!(
        !result.initial_first.is_empty(),
        "{}: long input before {:?} has no initial first candidate",
        result.tag,
        result.before
    );
}

fn smoke(model: LocalModelConfig, tag: &'static str) {
    let spec = ModelSpec::from_config(tag, model);
    let mut running = open_bridge(&spec);
    // Zhiyi with context must actually move the real first candidate (天 -> 甜); Tongbian
    // generates a sentence candidate and marks the frame.
    let (input, before) = if tag == "zhiyi-feather" {
        ("tian", "这个苹果很")
    } else {
        ("jintian", "")
    };
    let bridge = &mut running.bridge;
    send_keys(bridge, input, before);
    let initial_frame = poll_frame(bridge);
    let initial_first = first_text(&initial_frame);
    let mut marker = false;
    let mut update = Value::Null;
    for _ in 0..400 {
        thread::sleep(Duration::from_millis(50));
        update = bridge
            .request(json!({"Poll": {"session": 1}}))
            .unwrap_or_else(|| panic!("no poll response for {tag}"));
        if update["Update"]["frame"]["model_rescored"] == true {
            marker = true;
            break;
        }
    }
    assert!(
        update["Update"]["frame"]["candidates"]["items"]
            .as_array()
            .is_some_and(|items| !items.is_empty()),
        "{tag}: no candidates after model load: {update}"
    );
    assert!(marker, "{tag}: model never marked model_rescored: {update}");
    let final_items = update["Update"]["frame"]["candidates"]["items"]
        .as_array()
        .expect("items");
    let final_first = final_items[0]["text"].as_str().unwrap_or("");
    if tag == "zhiyi-feather" {
        assert_eq!(initial_first, "天", "{tag}: initial first candidate");
        assert_eq!(
            final_first, "甜",
            "{tag}: model did not rerank first candidate"
        );
    } else {
        assert!(
            final_items.iter().any(|item| item["kind"] == "Generated"),
            "{tag}: no Generated candidate: {update}"
        );
    }
    eprintln!(
        "{tag}: model loaded, model_rescored reached; first {initial_first} -> {final_first}"
    );
}

#[test]
#[ignore = "requires fetched dict/LM and downloaded qingjian models"]
fn zhiyi_saver_attaches() {
    smoke(
        LocalModelConfig {
            enabled: true,
            name: LocalModel::Zhiyi,
            zhiyi_model: "zhiyi-feather".to_owned(),
            zhiyi_tier: ZhiyiTier::Saver,
            ..LocalModelConfig::default()
        },
        "zhiyi-feather",
    );
}

#[test]
#[ignore = "requires fetched dict/LM and downloaded qingjian models"]
fn tongbian_attaches() {
    smoke(
        LocalModelConfig {
            enabled: true,
            name: LocalModel::Tongbian,
            ..LocalModelConfig::default()
        },
        "tongbian",
    );
}

#[test]
#[ignore = "requires fetched dict/LM and downloaded qingjian models"]
fn real_model_context_matrix() {
    let specs = model_specs();
    for spec in &specs {
        require_spec_resources(spec);
    }
    let started = Instant::now();
    for spec in &specs {
        for before in CONTEXTS {
            let result = run_case(spec, TIAN, before);
            assert_tian_row(&result, spec);
        }
    }
    eprintln!(
        "real_model_context_matrix: {} cases finished in {:.2}s",
        specs.len() * CONTEXTS.len(),
        started.elapsed().as_secs_f64()
    );
}

#[test]
#[ignore = "requires fetched dict/LM and downloaded qingjian models"]
fn real_model_long_input_matrix() {
    // Long inputs exercise the fixture's Tongbian generation and Zhiyi reranking paths. The
    // high-accuracy pumpkin tier is already covered by the Tian matrix; long-input inference on
    // the debug fixture is slow, so the long matrix keeps to the configs compared in results.log.
    let wanted = ["off", "zhiyi-feather", "tongbian"];
    let specs: Vec<ModelSpec> = model_specs()
        .into_iter()
        .filter(|spec| wanted.contains(&spec.tag))
        .collect();
    assert_eq!(
        specs.len(),
        wanted.len(),
        "long-input matrix is missing configured models"
    );
    for spec in &specs {
        require_spec_resources(spec);
    }
    let started = Instant::now();
    for spec in &specs {
        for before in CONTEXTS {
            let result = run_case(spec, LONG_INPUT, before);
            assert_long_input_row(&result, spec);
        }
    }
    eprintln!(
        "real_model_long_input_matrix: {} cases finished in {:.2}s",
        specs.len() * CONTEXTS.len(),
        started.elapsed().as_secs_f64()
    );
}
