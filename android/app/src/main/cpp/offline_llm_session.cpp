#include "offline_llm_internal.h"

#include <algorithm>
#include <climits>
#include <cmath>
#include <cstdio>
#include <unordered_map>

namespace mbrowser_llm {

namespace {
std::mutex gSessionsMutex;
std::unordered_map<jlong, std::shared_ptr<Session>> gSessions;
jlong gNextHandle = 1;

void appendUtf8CodePoint(std::string &out, uint32_t cp) {
    if (cp <= 0x7Fu) {
        out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7FFu) {
        out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp <= 0xFFFFu) {
        out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp <= 0x10FFFFu) {
        out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else {
        out.append("\xEF\xBF\xBD", 3);
    }
}

void clearContextMemory(Session &session) {
    if (session.context) {
        auto *mem = llama_get_memory(session.context.get());
        if (mem) llama_memory_clear(mem, true);
    }
    session.cachedTokens.clear();
}
} // namespace

void initLlamaOnce() {
    static std::once_flag init;
    std::call_once(init, [] {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
    });
}

std::shared_ptr<Session> lookupSession(jlong handle) {
    if (handle <= 0) return nullptr;
    std::lock_guard<std::mutex> lock(gSessionsMutex);
    auto it = gSessions.find(handle);
    return it == gSessions.end() ? nullptr : it->second;
}

bool StopCheck::active() const {
    if (env->ExceptionCheck()) return false;
    if (closed && closed->load(std::memory_order_acquire)) return false;
    if (cancelled && cancelled->load(std::memory_order_acquire)) return false;
    if (cancelGeneration && cancelGeneration->load(std::memory_order_acquire) != expectedCancelGeneration) {
        return false;
    }
    if (!callback) return true;
    return activeMethod && env->CallBooleanMethod(callback, activeMethod) == JNI_TRUE
        && !env->ExceptionCheck();
}

StopCheck stopCheck(
    JNIEnv *env,
    jobject callback,
    const std::atomic<bool> *cancelled,
    const std::atomic<bool> *closed,
    const std::atomic<uint64_t> *cancelGeneration,
    uint64_t expectedCancelGeneration
) {
    if (!callback) return {env, nullptr, nullptr, cancelled, closed, cancelGeneration, expectedCancelGeneration};
    jclass type = env->GetObjectClass(callback);
    jmethodID active = type ? env->GetMethodID(type, "active", "()Z") : nullptr;
    if (type) env->DeleteLocalRef(type);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return {env, callback, active, cancelled, closed, cancelGeneration, expectedCancelGeneration};
}

void fail(JNIEnv *env, const char *message) {
    if (env->ExceptionCheck()) return;
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type) {
        env->ThrowNew(type, message);
        env->DeleteLocalRef(type);
    }
}

jstring newUtf8String(JNIEnv *env, const char *data, size_t len) {
    if (!data || len > static_cast<size_t>(INT_MAX)) return nullptr;
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(len));
    if (!bytes) return nullptr;
    if (len > 0) {
        env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte *>(data));
    }
    jclass strCls = env->FindClass("java/lang/String");
    jmethodID ctor = strCls ? env->GetMethodID(strCls, "<init>", "([BLjava/lang/String;)V") : nullptr;
    jstring charset = (strCls && ctor) ? env->NewStringUTF("UTF-8") : nullptr;
    jstring out = (strCls && ctor && charset)
        ? static_cast<jstring>(env->NewObject(strCls, ctor, bytes, charset))
        : nullptr;
    if (charset) env->DeleteLocalRef(charset);
    if (strCls) env->DeleteLocalRef(strCls);
    env->DeleteLocalRef(bytes);
    return out;
}

float sanitizeFloat(float value, float fallback, float lo, float hi) {
    return std::isfinite(value) ? std::clamp(value, lo, hi) : fallback;
}

std::string text(JNIEnv *env, jstring value) {
    if (!value) return {};
    const jsize len = env->GetStringLength(value);
    if (len <= 0) return {};
    const jchar *chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};
    std::string result;
    result.reserve(static_cast<size_t>(len) * 2);
    for (jsize i = 0; i < len; ++i) {
        const uint32_t unit = chars[i];
        if (unit >= 0xD800u && unit <= 0xDBFFu) {
            if (i + 1 < len) {
                const uint32_t low = chars[i + 1];
                if (low >= 0xDC00u && low <= 0xDFFFu) {
                    const uint32_t cp = 0x10000u + (((unit - 0xD800u) << 10) | (low - 0xDC00u));
                    appendUtf8CodePoint(result, cp);
                    ++i;
                    continue;
                }
            }
            appendUtf8CodePoint(result, 0xFFFDu);
        } else if (unit >= 0xDC00u && unit <= 0xDFFFu) {
            appendUtf8CodePoint(result, 0xFFFDu);
        } else {
            appendUtf8CodePoint(result, unit);
        }
    }
    env->ReleaseStringChars(value, chars);
    return result;
}

std::string jsonEscape(const std::string &raw) {
    std::string out;
    out.reserve(raw.size() + 8);
    for (unsigned char ch : raw) {
        switch (ch) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (ch < 0x20) {
                    char hex[7];
                    std::snprintf(hex, sizeof(hex), "\\u%04x", static_cast<unsigned int>(ch));
                    out += hex;
                } else {
                    out += static_cast<char>(ch);
                }
                break;
        }
    }
    return out;
}

// Neutralize common special/control markers in untrusted chat message content so
// parse_special=true (needed for trusted template framing emitted by formatChat /
// LocalSlmTranslator) cannot be exploited for role breakout across GGUF templates.
std::string neutralizeControlMarkers(const std::string &raw) {
    static const char *const kMarkers[] = {
        "<|", "|>", "<start_of_turn>", "<end_of_turn>",
        "[INST]", "[/INST]", "<<SYS>>", "<</SYS>>",
        "<s>", "</s>", "<bos>", "<eos>",
        "<think>", "</think>"
    };
    std::string out = raw;
    for (const char *marker : kMarkers) {
        const std::string needle(marker);
        std::string safe = needle;
        safe.insert(1, "\xE2\x80\x8B");
        size_t pos = 0;
        while ((pos = out.find(needle, pos)) != std::string::npos) {
            out.replace(pos, needle.size(), safe);
            pos += safe.size();
        }
    }
    return out;
}

std::vector<llama_token> tokenizeSafe(const llama_vocab *vocab, const char *data, int size) {
    if (size <= 0 || static_cast<int64_t>(size) > kMaxPromptBytes) return {};
    const int64_t initialCap64 = static_cast<int64_t>(size) + 16;
    if (initialCap64 <= 0 || initialCap64 > INT_MAX || initialCap64 > kMaxTokenBuffer) return {};
    int cap = static_cast<int>(initialCap64);
    std::vector<llama_token> tokens(static_cast<size_t>(cap));
    int count = llama_tokenize(vocab, data, size, tokens.data(), cap, false, true);
    if (count < 0) {
        const int64_t needed64 = -static_cast<int64_t>(count) + 8;
        if (needed64 <= 0 || needed64 > INT_MAX || needed64 > kMaxTokenBuffer) return {};
        cap = static_cast<int>(needed64);
        tokens.resize(static_cast<size_t>(cap));
        count = llama_tokenize(vocab, data, size, tokens.data(), cap, false, true);
    }
    if (count <= 0) return {};
    tokens.resize(static_cast<size_t>(count));
    return tokens;
}

jlong openSessionImpl(
    JNIEnv *env,
    const std::string &path,
    jint threads,
    jint ctxSize,
    jint batchSize,
    jboolean kvQuantized,
    jobject callback
) {
    initLlamaOnce();
    if (path.empty()) {
        fail(env, "Пустой путь к локальной модели GGUF");
        return 0;
    }
    auto session = std::make_shared<Session>();
    auto stop = stopCheck(env, callback, &session->cancelled);
    if (!stop.active()) return 0;

    auto modelParams = llama_model_default_params();
    modelParams.n_gpu_layers = 0;
    modelParams.progress_callback = [](float, void *data) {
        return static_cast<StopCheck *>(data)->active();
    };
    modelParams.progress_callback_user_data = &stop;
    session->model.reset(llama_model_load_from_file(path.c_str(), modelParams));
    if (!stop.active()) return 0;
    if (!session->model) {
        fail(env, "Не удалось загрузить локальную модель GGUF");
        return 0;
    }

    const int safeThreads = std::clamp<int>(threads, 1, 16);
    const int trainCtx = llama_model_n_ctx_train(session->model.get());
    const int clampedMaxCtx = trainCtx > 0 ? std::min(32768, trainCtx) : 32768;
    const int safeCtx = std::clamp<int>(ctxSize, 512, std::max(512, clampedMaxCtx));
    const int safeBatch = std::clamp<int>(batchSize, 64, 2048);

    auto makeCtx = [&](ggml_type kvType) {
        auto contextParams = llama_context_default_params();
        contextParams.n_ctx = static_cast<uint32_t>(safeCtx);
        contextParams.n_batch = static_cast<uint32_t>(safeBatch);
        contextParams.n_ubatch = static_cast<uint32_t>(std::min(256, safeBatch));
        contextParams.type_k = kvType;
        contextParams.type_v = kvType;
        contextParams.n_threads = safeThreads;
        contextParams.n_threads_batch = safeThreads;
        return llama_init_from_model(session->model.get(), contextParams);
    };

    if (kvQuantized == JNI_TRUE) {
        session->context.reset(makeCtx(GGML_TYPE_Q8_0));
        if (!session->context) {
            session->context.reset(makeCtx(GGML_TYPE_F16));
        }
    } else {
        session->context.reset(makeCtx(GGML_TYPE_F16));
    }

    if (!session->context) {
        fail(env, "Недостаточно памяти для контекста локальной модели");
        return 0;
    }
    std::lock_guard<std::mutex> lock(gSessionsMutex);
    const jlong handle = gNextHandle++;
    gSessions.emplace(handle, std::move(session));
    return handle;
}

void cancelSession(jlong handle) {
    auto session = lookupSession(handle);
    if (session) {
        session->cancelGeneration.fetch_add(1, std::memory_order_release);
        session->cancelled.store(true, std::memory_order_release);
    }
}

void clearSessionMemory(jlong handle) {
    auto session = lookupSession(handle);
    if (!session) return;
    std::lock_guard<std::mutex> runLock(session->runMutex);
    clearContextMemory(*session);
}

void closeSession(jlong handle) {
    if (handle <= 0) return;
    std::shared_ptr<Session> erased;
    {
        std::lock_guard<std::mutex> lock(gSessionsMutex);
        auto it = gSessions.find(handle);
        if (it != gSessions.end()) {
            erased = std::move(it->second);
            gSessions.erase(it);
        }
    }
    if (erased) {
        erased->closed.store(true, std::memory_order_release);
        erased->cancelGeneration.fetch_add(1, std::memory_order_release);
        erased->cancelled.store(true, std::memory_order_release);
        if (erased->runMutex.try_lock()) {
            clearContextMemory(*erased);
            erased->runMutex.unlock();
        }
    }
}

jstring inspectModelJson(JNIEnv *env, const std::string &path) {
    initLlamaOnce();
    if (path.empty()) return nullptr;
    auto modelParams = llama_model_default_params();
    modelParams.vocab_only = true;
    modelParams.n_gpu_layers = 0;
    Model model(llama_model_load_from_file(path.c_str(), modelParams), llama_model_free);
    if (!model) return nullptr;

    char descBuf[256] = {};
    char archBuf[128] = {};
    char nameBuf[256] = {};
    llama_model_desc(model.get(), descBuf, sizeof(descBuf));
    llama_model_meta_val_str(model.get(), "general.architecture", archBuf, sizeof(archBuf));
    llama_model_meta_val_str(model.get(), "general.name", nameBuf, sizeof(nameBuf));
    const int32_t ctxTrain = llama_model_n_ctx_train(model.get());
    const uint64_t params = llama_model_n_params(model.get());
    const bool hasTmpl = llama_model_chat_template(model.get(), nullptr) != nullptr;

    std::string out = "{";
    out += "\"desc\":\"" + jsonEscape(descBuf) + "\",";
    out += "\"arch\":\"" + jsonEscape(archBuf) + "\",";
    out += "\"name\":\"" + jsonEscape(nameBuf) + "\",";
    out += "\"ctxTrain\":" + std::to_string(ctxTrain) + ",";
    out += "\"params\":" + std::to_string(params) + ",";
    out += "\"hasChatTemplate\":" + std::string(hasTmpl ? "true" : "false") + "}";
    return newUtf8String(env, out.data(), out.size());
}

jstring formatChatString(
    JNIEnv *env,
    jlong handle,
    jobjectArray roles,
    jobjectArray contents,
    jboolean addGenerationPrompt
) {
    auto session = lookupSession(handle);
    if (!session || !roles || !contents) return nullptr;
    std::lock_guard<std::mutex> runLock(session->runMutex);
    const char *tmpl = llama_model_chat_template(session->model.get(), nullptr);
    if (!tmpl) return nullptr;

    const jsize n = env->GetArrayLength(roles);
    if (n <= 0 || n != env->GetArrayLength(contents)) return nullptr;
    std::vector<std::string> roleStrs(static_cast<size_t>(n));
    std::vector<std::string> contentStrs(static_cast<size_t>(n));
    std::vector<llama_chat_message> msgs(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) {
        auto rObj = static_cast<jstring>(env->GetObjectArrayElement(roles, i));
        if (env->ExceptionCheck()) return nullptr;
        auto cObj = static_cast<jstring>(env->GetObjectArrayElement(contents, i));
        if (env->ExceptionCheck()) {
            if (rObj) env->DeleteLocalRef(rObj);
            return nullptr;
        }
        roleStrs[i] = text(env, rObj);
        std::string rawContent = text(env, cObj);
        contentStrs[i] = roleStrs[i] == "system" ? std::move(rawContent) : neutralizeControlMarkers(rawContent);
        if (rObj) env->DeleteLocalRef(rObj);
        if (cObj) env->DeleteLocalRef(cObj);
        msgs[i] = {roleStrs[i].c_str(), contentStrs[i].c_str()};
    }
    constexpr int64_t kMaxFormattedChatBytes = 4 * 1024 * 1024;
    std::vector<char> buf(4096);
    int32_t needed = llama_chat_apply_template(
        tmpl,
        msgs.data(),
        msgs.size(),
        addGenerationPrompt == JNI_TRUE,
        buf.data(),
        static_cast<int32_t>(buf.size())
    );
    if (needed < 0 || static_cast<int64_t>(needed) >= kMaxFormattedChatBytes) return nullptr;
    if (static_cast<size_t>(needed) >= buf.size()) {
        buf.resize(static_cast<size_t>(needed) + 1);
        needed = llama_chat_apply_template(
            tmpl,
            msgs.data(),
            msgs.size(),
            addGenerationPrompt == JNI_TRUE,
            buf.data(),
            static_cast<int32_t>(buf.size())
        );
        if (needed < 0 || static_cast<size_t>(needed) >= buf.size()) return nullptr;
    }
    buf[static_cast<size_t>(needed)] = '\0';
    return newUtf8String(env, buf.data(), static_cast<size_t>(needed));
}

} // namespace mbrowser_llm
