// SPDX-License-Identifier: GPL-3.0-or-later
//! Calls the vendored qingjian router directly. Input stays in this process; no socket, no server
//! daemon, and no Android-specific code in the engine.
#include "connection.h"
#include "qingjian_bridge.h"
#include <fcitx-utils/log.h>
#include <fcitx-utils/standardpaths.h>
#include <algorithm>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <initializer_list>
#include <sstream>
#include <stdexcept>

namespace {
std::string env(const char *name, const char *fallback = "") {
    const auto *value = std::getenv(name);
    return value && *value ? value : fallback;
}

std::string userDirectory() {
    const auto &paths = fcitx::StandardPaths::global();
    auto user = env("QINGJIAN_USER_DIR");
    if (user.empty()) user = (paths.userDirectory(fcitx::StandardPathsType::Data) / "qingjian").string();
    return user;
}

bool jsonFlag(const nlohmann::json &object, const char *key, bool fallback = false) {
    const auto found = object.find(key);
    return found != object.end() && found->is_boolean() ? found->get<bool>() : fallback;
}

std::string jsonText(const nlohmann::json &object, const char *key, const char *fallback = "") {
    const auto found = object.find(key);
    return found != object.end() && found->is_string() ? found->get<std::string>() : std::string(fallback);
}

long long jsonNumber(const nlohmann::json &object, const char *key, long long fallback = 0) {
    const auto found = object.find(key);
    if (found == object.end()) return fallback;
    if (found->is_number_integer()) return found->get<long long>();
    if (found->is_number_unsigned()) return static_cast<long long>(found->get<unsigned long long>());
    return fallback;
}

/// 只在模型加载 / 配置状态变化时记录脱敏事件，避免每个按键刷日志。
void logModelStatus(const std::string &user, bool force) {
    static std::string lastFingerprint;
    const auto status_file = std::filesystem::path(user) / "model-status.json";
    std::ifstream stream(status_file);
    if (!stream) return;
    nlohmann::json status;
    try {
        stream >> status;
    } catch (const std::exception &) {
        return;
    }
    if (!status.is_object()) return;
    const auto enabled = jsonFlag(status, "enabled");
    const auto name = jsonText(status, "name");
    const auto zhiyiModel = jsonText(status, "zhiyi_model");
    const auto zhiyiTier = jsonText(status, "zhiyi_tier");
    const auto sentenceLoaded = jsonFlag(status, "sentence_loaded");
    const auto generative = jsonFlag(status, "generative");
    const auto choiceLoaded = jsonFlag(status, "choice_loaded");
    const auto statusEpoch = jsonNumber(status, "status_epoch");
    const auto loadMs = jsonNumber(status, "model_load_ms", -1);
    const auto error = jsonText(status, "last_error");
    const auto loaded = sentenceLoaded || choiceLoaded;
    const char *state = !enabled ? "disabled"
        : loaded ? "loaded"
        : (error == "model_file_missing" || error == "model_load_failed") ? "failed"
        : "loading";
    std::ostringstream fingerprint;
    fingerprint << statusEpoch << '|' << enabled << '|' << name << '|' << zhiyiModel << '|'
                << zhiyiTier << '|' << sentenceLoaded << '|' << generative << '|' << choiceLoaded
                << '|' << loadMs << '|' << error;
    if (!force && fingerprint.str() == lastFingerprint) return;
    lastFingerprint = fingerprint.str();
    FCITX_INFO() << "Qingjian model status: state=" << state
                 << " status_epoch=" << statusEpoch
                 << " enabled=" << (enabled ? "true" : "false")
                 << " name=" << name << " zhiyi_model=" << zhiyiModel
                 << " zhiyi_tier=" << zhiyiTier
                 << " sentence_loaded=" << (sentenceLoaded ? "true" : "false")
                 << " generative=" << (generative ? "true" : "false")
                 << " choice_loaded=" << (choiceLoaded ? "true" : "false")
                 << " load_ms=" << loadMs
                 << " error=" << (error.empty() ? "none" : error);
}
}

namespace qingjian {
Connection::~Connection() {
    if (preloaded_.valid()) {
        try {
            if (auto *handle = preloaded_.get()) qingjian_bridge_destroy(handle);
        } catch (const std::exception &error) {
            FCITX_WARN() << "Qingjian bridge preload error: " << error.what();
        }
        preloaded_ = std::future<QjHandle *>();
    }
    close();
}

std::string Connection::config() const {
    namespace fs = std::filesystem;
    const auto &paths = fcitx::StandardPaths::global();
    auto resources = env("QINGJIAN_RESOURCES");
    if (resources.empty()) {
        auto located = paths.locate(fcitx::StandardPathsType::Data, "qingjian/dict.qj");
        if (located.empty()) located = paths.locate(fcitx::StandardPathsType::Data, "qingjian/dict.tsv");
        if (!located.empty()) resources = located.parent_path().string();
    }
    auto dict = env("QINGJIAN_DICT");
    if (dict.empty() && !resources.empty()) {
        for (const auto *name : {"dict.qj", "dict.tsv"}) {
            const auto candidate = fs::path(resources) / name;
            if (fs::is_regular_file(candidate)) {
                dict = candidate.string();
                break;
            }
        }
    }
    auto user = userDirectory();
    if (dict.empty() || user.empty())
        throw std::runtime_error("qingjian dictionary or user directory is missing");

    nlohmann::json model = {
        {"enabled", false},
        {"name", "tongbian"},
        {"zhiyi_model", "zhiyi"},
        {"zhiyi_tier", "balanced"},
    };
    std::string scheme = env("QINGJIAN_SCHEME", "pinyin");
    const auto config_file = fs::path(user) / "model.json";
    const auto config_file_present = fs::is_regular_file(config_file);
    bool config_valid = true;
    if (config_file_present) {
        std::ifstream stream(config_file);
        if (stream) {
            try {
                nlohmann::json saved;
                stream >> saved;
                if (saved.is_object()) {
                    if (const auto found = saved.find("scheme");
                        found != saved.end() && found->is_string())
                        scheme = found->get<std::string>();
                    saved.erase("scheme");
                    model = saved;
                }
            } catch (const std::exception &) {
                config_valid = false;
                FCITX_WARN() << "Qingjian model.json is not valid JSON; keeping the model disabled";
                model = {{"enabled", false}};
            }
        }
    }
    if (const auto selected = env("QINGJIAN_MODEL"); !selected.empty()) {
        model["enabled"] = selected == "tongbian" || selected == "zhiyi";
        model["name"] = selected == "zhiyi" ? "zhiyi" : "tongbian";
    }
    if (const auto tier = env("QINGJIAN_ZHIYI_TIER"); !tier.empty()) model["zhiyi_tier"] = tier;
    if (const auto version = env("QINGJIAN_ZHIYI_MODEL"); !version.empty()) model["zhiyi_model"] = version;

    nlohmann::json general = {
        {"page_size", 9},
        {"preedit", "both"},
        {"layout", "vertical"},
        {"english_candidates", true},
        {"chinese_first", false},
        {"spelling_correction", true},
        {"zero_initial_abbreviation", false},
        {"full_width_punctuation", true},
        {"english_full_width_punctuation", false},
    };
    const auto settings_file = fs::path(user) / "settings.json";
    if (fs::is_regular_file(settings_file)) {
        std::ifstream stream(settings_file);
        if (stream) {
            try {
                nlohmann::json saved;
                stream >> saved;
                if (saved.is_object()) {
                    auto number = [&](const char *key, int fallback, int low, int high) {
                        const auto found = saved.find(key);
                        if (found == saved.end() || !found->is_number_integer()) return fallback;
                        return std::clamp(found->get<int>(), low, high);
                    };
                    auto flag = [&](const char *key, bool fallback) {
                        const auto found = saved.find(key);
                        return found != saved.end() && found->is_boolean() ? found->get<bool>() : fallback;
                    };
                    auto choice = [&](const char *key, const char *fallback, std::initializer_list<const char *> allowed) {
                        const auto found = saved.find(key);
                        if (found == saved.end() || !found->is_string()) return std::string(fallback);
                        const auto value = found->get<std::string>();
                        for (const auto *item : allowed)
                            if (value == item) return value;
                        return std::string(fallback);
                    };
                    general["page_size"] = number("page_size", 9, 1, 10);
                    general["preedit"] = choice("preedit", "both", {"both", "inline", "window"});
                    general["layout"] = choice("layout", "vertical", {"vertical", "horizontal"});
                    general["english_candidates"] = flag("english_candidates", true);
                    general["chinese_first"] = flag("chinese_first", false);
                    general["spelling_correction"] = flag("spelling_correction", true);
                    general["zero_initial_abbreviation"] = flag("zero_initial_abbreviation", false);
                    general["full_width_punctuation"] = flag("full_width_punctuation", true);
                    general["english_full_width_punctuation"] =
                        flag("english_full_width_punctuation", false);
                }
            } catch (const std::exception &) {
                FCITX_WARN() << "Qingjian settings.json is not valid JSON; using defaults";
            }
        }
    }

    std::error_code ec;
    const auto downloads_present = fs::is_directory(fs::path(user) / "downloads/models", ec);
    const auto bundled_models_present = !resources.empty()
        && fs::is_directory(fs::path(resources) / "data/models", ec);
    FCITX_INFO() << "Qingjian discovery: dict=" << (dict.empty() ? "missing" : "found")
                 << " data=" << (resources.empty() ? "missing" : "found")
                 << " downloads=" << (downloads_present ? "present" : "absent")
                 << " bundled_models=" << (bundled_models_present ? "present" : "absent");
    const auto config_enabled = jsonFlag(model, "enabled");
    const auto config_name = jsonText(model, "name", "tongbian");
    const auto config_zhiyi_model = jsonText(model, "zhiyi_model", "zhiyi");
    const auto config_zhiyi_tier = jsonText(model, "zhiyi_tier", "balanced");
    FCITX_INFO() << "Qingjian model config: enabled=" << (config_enabled ? "true" : "false")
                 << " name=" << config_name
                 << " zhiyi_model=" << config_zhiyi_model
                 << " zhiyi_tier=" << config_zhiyi_tier
                 << " source=" << (config_file_present ? "file" : "default")
                 << " valid=" << (config_valid ? "true" : "false");

    nlohmann::json value = {
        {"dict", dict},
        {"user", user},
        {"bundled_root", resources.empty() ? nlohmann::json(nullptr) : nlohmann::json(resources)},
        {"model", model},
        {"scheme", scheme},
        {"general", general},
    };
    return value.dump();
}

void Connection::preload() {
    if (handle_ || preloaded_.valid()) return;
    preloaded_ = std::async(std::launch::async, [this] { return build(); });
}

QjHandle *Connection::build() {
    try {
        const auto value = config();
        auto *handle = qingjian_bridge_new(value.c_str());
        if (!handle) FCITX_WARN() << "Qingjian bridge failed to start; config=" << value;
        return handle;
    } catch (const std::exception &error) {
        FCITX_WARN() << "Qingjian bridge configuration error: " << error.what();
        return nullptr;
    }
}

bool Connection::open() {
    if (handle_) return true;
    try {
        if (preloaded_.valid()) {
            // Move the future out before get(): the future must not keep the same raw handle
            // for close()/destructor to destroy a second time, and a failed preload must not
            // stay cached forever.
            auto pending = std::move(preloaded_);
            handle_ = pending.get();
        } else {
            handle_ = build();
        }
        if (!handle_) return false;
        FCITX_INFO() << "Qingjian in-process bridge started";
        logModelStatus(userDirectory(), true);
        return true;
    } catch (const std::exception &error) {
        FCITX_WARN() << "Qingjian bridge open error: " << error.what();
        return false;
    }
}

bool Connection::send(const nlohmann::json &message, nlohmann::json *response) {
    if (!handle_) return false;
    const auto request = message.dump();
    char *reply = qingjian_bridge_request(handle_, request.c_str());
    if (!reply) return false;
    bool ok = true;
    if (response) {
        try {
            *response = nlohmann::json::parse(reply);
        } catch (const std::exception &) {
            ok = false;
        }
    }
    qingjian_bridge_free_string(reply);
    return ok;
}

void Connection::tick() {
    if (!handle_) return;
    qingjian_bridge_tick(handle_);
    logModelStatus(userDirectory(), false);
}

void Connection::close() {
    if (preloaded_.valid()) {
        // A preloaded bridge that was never opened still belongs to the future.
        try {
            if (auto *pending = preloaded_.get()) qingjian_bridge_destroy(pending);
        } catch (const std::exception &error) {
            FCITX_WARN() << "Qingjian bridge preload error: " << error.what();
        }
        preloaded_ = std::future<QjHandle *>();
    }
    if (handle_) {
        qingjian_bridge_destroy(handle_);
        handle_ = nullptr;
    }
}
}
