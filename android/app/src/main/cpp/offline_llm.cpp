#include <jni.h>
#include <llama.h>

#include <algorithm>
#include <cmath>
#include <climits>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace {
using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;
using Sampler = std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)>;
using Clock = std::chrono::steady_clock;

struct Session {
    Model model{nullptr, llama_model_free};
    Context context{nullptr, llama_free};
    std::vector<llama_token> cachedTokens;
    std::mutex runMutex;
    std::atomic<bool> cancelled{false};
};

std::mutex gSessionsMutex;
std::unordered_map<jlong, std::shared_ptr<Session>> gSessions;
jlong gNextHandle = 1;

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

struct StopCheck {
    JNIEnv *env;
    jobject callback;
    jmethodID activeMethod;
    const std::atomic<bool> *cancelled;

    bool active() const {
        if (env->ExceptionCheck()) return false;
        if (cancelled && cancelled->load(std::memory_order_acquire)) return false;
        if (!callback) return true;
        return activeMethod && env->CallBooleanMethod(callback, activeMethod) == JNI_TRUE
            && !env->ExceptionCheck();
    }
};

StopCheck stopCheck(JNIEnv *env, jobject callback, const std::atomic<bool> *cancelled) {
    if (!callback) return {env, nullptr, nullptr, cancelled};
    jclass type = env->GetObjectClass(callback);
    jmethodID active = type ? env->GetMethodID(type, "active", "()Z") : nullptr;
    if (type) env->DeleteLocalRef(type);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return {env, callback, active, cancelled};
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

jlong elapsedMs(Clock::time_point from, Clock::time_point to) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(to - from).count();
}

struct AbortCheck {
    const StopCheck *stop;
    Clock::time_point next;
    bool aborted = false;
};

bool shouldAbort(void *data) {
    auto *check = static_cast<AbortCheck *>(data);
    if (check->aborted) return true;
    const auto now = Clock::now();
    if (now < check->next) return false;
    check->next = now + std::chrono::milliseconds(50);
    check->aborted = !check->stop->active();
    return check->aborted;
}

struct AbortScope {
    llama_context *context;
    ~AbortScope() { llama_set_abort_callback(context, nullptr, nullptr); }
};

void report(JNIEnv *env, jlongArray stats, jlong promptTokens, jlong outputTokens,
            jlong prefillMs, jlong firstTokenMs, jlong totalMs) {
    if (!stats || env->GetArrayLength(stats) < 5) return;
    const jlong values[5] = {promptTokens, outputTokens, prefillMs, firstTokenMs, totalMs};
    env->SetLongArrayRegion(stats, 0, 5, values);
}

struct StreamEmitter {
    JNIEnv *env;
    jobject sink;
    jmethodID onTokenMethod;

    void emit(const char *bytes, int len, jint generated, jlong ttftMs) const {
        if (!sink || !onTokenMethod || len <= 0) return;
        jbyteArray arr = env->NewByteArray(len);
        if (!arr) return;
        env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte *>(bytes));
        env->CallVoidMethod(sink, onTokenMethod, arr, generated, ttftMs);
        env->DeleteLocalRef(arr);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
};

StreamEmitter makeStreamEmitter(JNIEnv *env, jobject sink) {
    if (!sink) return {env, nullptr, nullptr};
    jclass cls = env->GetObjectClass(sink);
    jmethodID method = cls ? env->GetMethodID(cls, "onToken", "([BIJ)V") : nullptr;
    if (cls) env->DeleteLocalRef(cls);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return {env, sink, method};
}

std::vector<llama_token> tokenizeSafe(const llama_vocab *vocab, const char *data, int size) {
    if (size <= 0) return {};
    int cap = size + 16;
    std::vector<llama_token> tokens(cap);
    int count = llama_tokenize(vocab, data, size, tokens.data(), cap, false, true);
    if (count < 0) {
        cap = -count + 8;
        tokens.resize(cap);
        count = llama_tokenize(vocab, data, size, tokens.data(), cap, false, true);
    }
    if (count <= 0) return {};
    tokens.resize(count);
    return tokens;
}

jbyteArray runCompletion(
    JNIEnv *env, Session &session, jbyteArray input, int outputLimit,
    llama_sampler *chain, jobject callback, jlongArray stats, jobject tokenSink = nullptr
) {
    if (!input) {
        fail(env, "Пустой запрос для локальной модели");
        return nullptr;
    }
    std::lock_guard<std::mutex> runLock(session.runMutex);
    session.cancelled.store(false, std::memory_order_release);
    const auto started = Clock::now();
    const auto stop = stopCheck(env, callback, &session.cancelled);
    if (!stop.active()) return nullptr;
    const auto emitter = makeStreamEmitter(env, tokenSink);
    const auto *vocab = llama_model_get_vocab(session.model.get());
    const auto size = env->GetArrayLength(input);
    if (size <= 0) {
        fail(env, "Пустой запрос для локальной модели");
        return nullptr;
    }
    std::vector<char> prompt(static_cast<size_t>(size));
    env->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte *>(prompt.data()));
    if (env->ExceptionCheck()) return nullptr;
    std::vector<llama_token> tokens = tokenizeSafe(vocab, prompt.data(), size);
    const int count = static_cast<int>(tokens.size());
    if (count <= 0) {
        fail(env, "Не удалось разобрать запрос для локальной модели");
        return nullptr;
    }
    const int nCtx = static_cast<int>(llama_n_ctx(session.context.get()));
    if (static_cast<int64_t>(count) + static_cast<int64_t>(outputLimit) > static_cast<int64_t>(nCtx)) {
        report(env, stats, count, 0, 0, 0, elapsedMs(started, Clock::now()));
        return env->NewByteArray(0);
    }
    AbortCheck abortCheck{&stop, Clock::now()};
    llama_set_abort_callback(session.context.get(), shouldAbort, &abortCheck);
    const AbortScope abortScope{session.context.get()};
    auto *mem = llama_get_memory(session.context.get());
    int commonLen = 0;
    const int maxCommon = std::min(static_cast<int>(session.cachedTokens.size()), std::max(0, count - 1));
    while (commonLen < maxCommon && session.cachedTokens[commonLen] == tokens[commonLen]) {
        ++commonLen;
    }
    if (commonLen > 0) {
        if (!llama_memory_seq_rm(mem, 0, commonLen, -1)) {
            llama_memory_clear(mem, false);
            commonLen = 0;
        }
    } else {
        llama_memory_clear(mem, false);
    }
    session.cachedTokens.clear();
    const int batchCap = std::max(64, static_cast<int>(llama_n_batch(session.context.get())));
    for (int offset = commonLen; offset < count; offset += batchCap) {
        if (!stop.active()) {
            llama_memory_clear(mem, false);
            return nullptr;
        }
        auto batch = llama_batch_get_one(tokens.data() + offset, std::min(batchCap, count - offset));
        const int status = llama_decode(session.context.get(), batch);
        if (abortCheck.aborted || session.cancelled.load(std::memory_order_acquire)) {
            llama_memory_clear(mem, false);
            return nullptr;
        }
        if (status != 0) {
            llama_memory_clear(mem, false);
            fail(env, "Не удалось обработать контекст локальной модели");
            return nullptr;
        }
    }
    const jlong prefillMs = elapsedMs(started, Clock::now());
    jlong firstTokenMs = 0;
    int generated = 0;
    std::string completed;
    std::vector<llama_token> newTokens(tokens.begin(), tokens.begin() + count);
    for (int step = 0; step < outputLimit; ++step) {
        if (!stop.active()) {
            llama_memory_clear(mem, false);
            return nullptr;
        }
        auto token = llama_sampler_sample(chain, session.context.get(), -1);
        if (step == 0) firstTokenMs = elapsedMs(started, Clock::now());
        if (llama_vocab_is_eog(vocab, token)) break;
        ++generated;
        char piece[256];
        std::vector<char> bigPiece;
        const char *piecePtr = piece;
        int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length < 0) {
            const int64_t needed = -static_cast<int64_t>(length);
            if (needed > 0 && needed <= 8192) {
                bigPiece.resize(static_cast<size_t>(needed));
                length = llama_token_to_piece(vocab, token, bigPiece.data(), static_cast<int32_t>(needed), 0, false);
                piecePtr = bigPiece.data();
            }
            if (length < 0) {
                llama_memory_clear(mem, false);
                fail(env, "Локальная модель вернула слишком длинный токен");
                return nullptr;
            }
        }
        completed.append(piecePtr, static_cast<size_t>(length));
        emitter.emit(piecePtr, length, generated, firstTokenMs);
        if (step + 1 >= outputLimit) break;
        const int status = llama_decode(session.context.get(), llama_batch_get_one(&token, 1));
        if (abortCheck.aborted || session.cancelled.load(std::memory_order_acquire)) {
            llama_memory_clear(mem, false);
            return nullptr;
        }
        if (status != 0) {
            llama_memory_clear(mem, false);
            fail(env, "Не удалось завершить ответ локальной модели");
            return nullptr;
        }
        newTokens.push_back(token);
    }
    session.cachedTokens = std::move(newTokens);
    report(env, stats, count, generated, prefillMs, firstTokenMs, elapsedMs(started, Clock::now()));
    auto result = env->NewByteArray(static_cast<jsize>(completed.size()));
    if (result) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(completed.size()),
                                reinterpret_cast<const jbyte *>(completed.data()));
    }
    return result;
}

jlong openSessionImpl(
    JNIEnv *env, const std::string &path, jint threads, jint ctxSize,
    jint batchSize, jboolean kvQuantized, jobject callback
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

Sampler buildSamplerChain(
    const llama_vocab *vocab, const std::string &grammar, float temperature, float topP, float repeatPenalty
) {
    Sampler chain(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (!grammar.empty()) {
        auto *constrained = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (!constrained) return Sampler(nullptr, llama_sampler_free);
        llama_sampler_chain_add(chain.get(), constrained);
    }
    const float cleanTemp = std::isfinite(temperature) ? temperature : 0.0f;
    if (cleanTemp <= 0.01f) {
        llama_sampler_chain_add(chain.get(), llama_sampler_init_greedy());
    } else {
        const float safeTopP = sanitizeFloat(topP, 0.9f, 0.05f, 1.0f);
        const float safeRep = sanitizeFloat(repeatPenalty, 1.1f, 1.0f, 1.5f);
        const float safeTemp = sanitizeFloat(cleanTemp, 0.7f, 0.05f, 2.0f);
        llama_sampler_chain_add(chain.get(), llama_sampler_init_top_k(40));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_top_p(safeTopP, 1));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, safeRep, 0.0f, 0.0f));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_temp(safeTemp));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }
    return chain;
}
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_open(
    JNIEnv *env, jobject, jstring file, jint threads, jobject callback
) {
    return openSessionImpl(env, text(env, file), threads, 4096, 512, JNI_TRUE, callback);
}

extern "C" JNIEXPORT jlong JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_openEx(
    JNIEnv *env, jobject, jstring file, jintArray intParams, jboolean kvQuantized, jobject callback
) {
    jint vals[3] = {4, 4096, 512};
    if (intParams && env->GetArrayLength(intParams) >= 3) {
        env->GetIntArrayRegion(intParams, 0, 3, vals);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    return openSessionImpl(env, text(env, file), vals[0], vals[1], vals[2], kvQuantized, callback);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_complete(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jstring rules, jobject callback, jlongArray stats
) {
    auto session = lookupSession(handle);
    if (!session) {
        fail(env, "Локальная модель не открыта");
        return nullptr;
    }
    const auto *vocab = llama_model_get_vocab(session->model.get());
    const std::string grammar = text(env, rules);
    if (grammar.empty()) {
        fail(env, "Не задана схема команд модели");
        return nullptr;
    }
    auto chain = buildSamplerChain(vocab, grammar, 0.0f, 1.0f, 1.0f);
    if (!chain) {
        fail(env, "Не удалось применить схему команд модели");
        return nullptr;
    }
    return runCompletion(env, *session, input, 400, chain.get(), callback, stats);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_completeStreaming(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jstring rules, jobject callback, jobject tokenSink, jlongArray stats
) {
    auto session = lookupSession(handle);
    if (!session) {
        fail(env, "Локальная модель не открыта");
        return nullptr;
    }
    const auto *vocab = llama_model_get_vocab(session->model.get());
    const std::string grammar = text(env, rules);
    if (grammar.empty()) {
        fail(env, "Не задана схема команд модели");
        return nullptr;
    }
    auto chain = buildSamplerChain(vocab, grammar, 0.0f, 1.0f, 1.0f);
    if (!chain) {
        fail(env, "Не удалось применить схему команд модели");
        return nullptr;
    }
    return runCompletion(env, *session, input, 640, chain.get(), callback, stats, tokenSink);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_completeStreamingEx(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jstring rules, jfloatArray params, jobject bridge
) {
    auto session = lookupSession(handle);
    if (!session) {
        fail(env, "Локальная модель не открыта");
        return nullptr;
    }
    jfloat pvals[4] = {768.0f, 0.6f, 0.9f, 1.08f};
    if (params && env->GetArrayLength(params) >= 4) {
        env->GetFloatArrayRegion(params, 0, 4, pvals);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    jlongArray stats = nullptr;
    jobject callback = nullptr;
    jobject tokenSink = nullptr;
    if (bridge) {
        jclass cls = env->GetObjectClass(bridge);
        jfieldID cbField = cls ? env->GetFieldID(cls, "cancellation", "Lapp/mbrowser/engine/agent/OfflineAgentNative$Cancellation;") : nullptr;
        jfieldID sinkField = cls ? env->GetFieldID(cls, "tokenSink", "Lapp/mbrowser/engine/agent/OfflineAgentNative$TokenSink;") : nullptr;
        jfieldID statsField = cls ? env->GetFieldID(cls, "stats", "[J") : nullptr;
        if (cbField) callback = env->GetObjectField(bridge, cbField);
        if (sinkField) tokenSink = env->GetObjectField(bridge, sinkField);
        if (statsField) stats = static_cast<jlongArray>(env->GetObjectField(bridge, statsField));
        if (cls) env->DeleteLocalRef(cls);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    const auto *vocab = llama_model_get_vocab(session->model.get());
    const std::string grammar = text(env, rules);
    auto chain = buildSamplerChain(vocab, grammar, pvals[1], pvals[2], pvals[3]);
    if (!chain) {
        if (callback) env->DeleteLocalRef(callback);
        if (tokenSink) env->DeleteLocalRef(tokenSink);
        if (stats) env->DeleteLocalRef(stats);
        fail(env, "Не удалось применить схему команд модели");
        return nullptr;
    }
    const int outputLimit = static_cast<int>(sanitizeFloat(pvals[0], 512.0f, 16.0f, 4096.0f));
    jbyteArray out = runCompletion(env, *session, input, outputLimit, chain.get(), callback, stats, tokenSink);
    if (callback) env->DeleteLocalRef(callback);
    if (tokenSink) env->DeleteLocalRef(tokenSink);
    if (stats) env->DeleteLocalRef(stats);
    return out;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_completeText(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jint maxTokens, jfloat temperature, jobject callback, jlongArray stats
) {
    auto session = lookupSession(handle);
    if (!session) {
        fail(env, "Локальная модель не открыта");
        return nullptr;
    }
    const auto *vocab = llama_model_get_vocab(session->model.get());
    const int outputLimit = std::clamp<int>(maxTokens, 32, 2048);
    Sampler chain(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    const float cleanTemp = std::isfinite(temperature) ? temperature : 0.0f;
    if (cleanTemp <= 0.01f) {
        llama_sampler_chain_add(chain.get(), llama_sampler_init_greedy());
    } else {
        const float safeTemp = sanitizeFloat(cleanTemp, 0.7f, 0.05f, 2.0f);
        llama_sampler_chain_add(chain.get(), llama_sampler_init_top_k(20));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_top_p(0.6f, 1));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.05f, 0.0f, 0.0f));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_temp(safeTemp));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_dist(42));
    }
    return runCompletion(env, *session, input, outputLimit, chain.get(), callback, stats);
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_inspectModel(JNIEnv *env, jobject, jstring file) {
    initLlamaOnce();
    const std::string path = text(env, file);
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

extern "C" JNIEXPORT jstring JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_formatChat(
    JNIEnv *env, jobject, jlong handle, jobjectArray roles, jobjectArray contents, jboolean addGenerationPrompt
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
        contentStrs[i] = text(env, cObj);
        if (rObj) env->DeleteLocalRef(rObj);
        if (cObj) env->DeleteLocalRef(cObj);
        msgs[i] = {roleStrs[i].c_str(), contentStrs[i].c_str()};
    }
    constexpr int64_t kMaxFormattedChatBytes = 4 * 1024 * 1024;
    std::vector<char> buf(4096);
    int32_t needed = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), addGenerationPrompt == JNI_TRUE, buf.data(), static_cast<int32_t>(buf.size()));
    if (needed < 0 || static_cast<int64_t>(needed) >= kMaxFormattedChatBytes) return nullptr;
    if (static_cast<size_t>(needed) >= buf.size()) {
        buf.resize(static_cast<size_t>(needed) + 1);
        needed = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), addGenerationPrompt == JNI_TRUE, buf.data(), static_cast<int32_t>(buf.size()));
        if (needed < 0 || static_cast<size_t>(needed) >= buf.size()) return nullptr;
    }
    buf[static_cast<size_t>(needed)] = '\0';
    return newUtf8String(env, buf.data(), static_cast<size_t>(needed));
}

extern "C" JNIEXPORT void JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_cancel(JNIEnv *, jobject, jlong handle) {
    auto session = lookupSession(handle);
    if (session) session->cancelled.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_clearMemory(JNIEnv *, jobject, jlong handle) {
    auto session = lookupSession(handle);
    if (!session) return;
    std::lock_guard<std::mutex> runLock(session->runMutex);
    auto *mem = llama_get_memory(session->context.get());
    if (mem) llama_memory_clear(mem, true);
    session->cachedTokens.clear();
}

extern "C" JNIEXPORT void JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_close(JNIEnv *, jobject, jlong handle) {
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
    if (erased) erased->cancelled.store(true, std::memory_order_release);
}
