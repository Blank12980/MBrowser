#include <jni.h>
#include <llama.h>

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {
using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;
using Sampler = std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)>;

struct Session {
    Model model{nullptr, llama_model_free};
    Context context{nullptr, llama_free};
    std::vector<llama_token> cachedTokens;
};

struct StopCheck {
    JNIEnv *env;
    jobject callback;
    jmethodID activeMethod;

    bool active() const {
        return activeMethod && env->CallBooleanMethod(callback, activeMethod) == JNI_TRUE
            && !env->ExceptionCheck();
    }
};

StopCheck stopCheck(JNIEnv *env, jobject callback) {
    jclass type = env->GetObjectClass(callback);
    jmethodID active = type ? env->GetMethodID(type, "active", "()Z") : nullptr;
    if (type) env->DeleteLocalRef(type);
    return {env, callback, active};
}

void fail(JNIEnv *env, const char *message) {
    if (env->ExceptionCheck()) return;
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type) env->ThrowNew(type, message);
}

std::string text(JNIEnv *env, jstring value) {
    const char *utf = env->GetStringUTFChars(value, nullptr);
    if (!utf) return {};
    std::string result(utf);
    env->ReleaseStringUTFChars(value, utf);
    return result;
}

using Clock = std::chrono::steady_clock;

jlong elapsedMs(Clock::time_point from, Clock::time_point to) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(to - from).count();
}

/**
 * Lets ggml stop between graph nodes, so a slow batch on a device short of memory does not
 * outlive the deadline or the stop button. ggml calls it on thread 0, which is the calling JNI
 * thread when OpenMP is off, so the JNI check is valid here. It is rate limited to 50 ms.
 */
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

/** [prompt tokens, output tokens, prefill ms, time to first token ms, total ms]. */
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

jbyteArray runCompletion(
    JNIEnv *env, Session &session, jbyteArray input, int outputLimit,
    llama_sampler *chain, jobject callback, jlongArray stats, jobject tokenSink = nullptr
) {
    const auto started = Clock::now();
    const auto stop = stopCheck(env, callback);
    if (!stop.active()) return nullptr;
    const auto emitter = makeStreamEmitter(env, tokenSink);
    const auto *vocab = llama_model_get_vocab(session.model.get());
    const auto size = env->GetArrayLength(input);
    std::vector<char> prompt(size);
    env->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte *>(prompt.data()));
    if (env->ExceptionCheck()) return nullptr;
    std::vector<llama_token> tokens(size + 16);
    const int count = llama_tokenize(vocab, prompt.data(), size, tokens.data(), tokens.size(), false, true);
    if (count <= 0) {
        fail(env, "Не удалось разобрать запрос для локальной модели");
        return nullptr;
    }
    if (count + outputLimit > static_cast<int>(llama_n_ctx(session.context.get()))) {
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
    constexpr int kBatchCap = 512;
    for (int offset = commonLen; offset < count; offset += kBatchCap) {
        if (!stop.active()) {
            llama_memory_clear(mem, false);
            return nullptr;
        }
        auto batch = llama_batch_get_one(tokens.data() + offset, std::min(kBatchCap, count - offset));
        const int status = llama_decode(session.context.get(), batch);
        if (abortCheck.aborted) {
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
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length < 0) {
            llama_memory_clear(mem, false);
            fail(env, "Локальная модель вернула слишком длинный токен");
            return nullptr;
        }
        completed.append(piece, length);
        emitter.emit(piece, length, generated, firstTokenMs);
        if (step + 1 >= outputLimit) break;
        const int status = llama_decode(session.context.get(), llama_batch_get_one(&token, 1));
        if (abortCheck.aborted) {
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
    if (result) env->SetByteArrayRegion(result, 0, completed.size(), reinterpret_cast<const jbyte *>(completed.data()));
    return result;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_open(
    JNIEnv *env, jobject, jstring file, jint threads, jobject callback
) {
    static std::once_flag init;
    std::call_once(init, [] {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
    });
    const std::string path = text(env, file);
    auto stop = stopCheck(env, callback);
    if (!stop.active()) return 0;
    auto session = std::make_unique<Session>();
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
    auto contextParams = llama_context_default_params();
    contextParams.n_ctx = 4096;
    contextParams.n_batch = 512;
    contextParams.n_ubatch = 256;
    contextParams.type_k = GGML_TYPE_Q8_0;
    contextParams.type_v = GGML_TYPE_Q8_0;
    contextParams.n_threads = threads;
    contextParams.n_threads_batch = threads;
    session->context.reset(llama_init_from_model(session->model.get(), contextParams));
    if (!session->context) {
        fail(env, "Недостаточно памяти для контекста локальной модели");
        return 0;
    }
    return reinterpret_cast<jlong>(session.release());
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_complete(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jstring rules, jobject callback, jlongArray stats
) {
    auto &session = *reinterpret_cast<Session *>(handle);
    const auto *vocab = llama_model_get_vocab(session.model.get());
    const std::string grammar = text(env, rules);
    Sampler chain(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    auto *constrained = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
    if (!constrained) {
        fail(env, "Не удалось применить схему команд модели");
        return nullptr;
    }
    llama_sampler_chain_add(chain.get(), constrained);
    llama_sampler_chain_add(chain.get(), llama_sampler_init_greedy());
    return runCompletion(env, session, input, 400, chain.get(), callback, stats);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_completeStreaming(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jstring rules, jobject callback, jobject tokenSink, jlongArray stats
) {
    auto &session = *reinterpret_cast<Session *>(handle);
    const auto *vocab = llama_model_get_vocab(session.model.get());
    const std::string grammar = text(env, rules);
    Sampler chain(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    auto *constrained = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
    if (!constrained) {
        fail(env, "Не удалось применить схему команд модели");
        return nullptr;
    }
    llama_sampler_chain_add(chain.get(), constrained);
    llama_sampler_chain_add(chain.get(), llama_sampler_init_greedy());
    return runCompletion(env, session, input, 640, chain.get(), callback, stats, tokenSink);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_completeText(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jint maxTokens, jfloat temperature, jobject callback, jlongArray stats
) {
    auto &session = *reinterpret_cast<Session *>(handle);
    const auto *vocab = llama_model_get_vocab(session.model.get());
    const int outputLimit = std::clamp<int>(maxTokens, 32, 2048);
    Sampler chain(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (temperature <= 0.01f) {
        llama_sampler_chain_add(chain.get(), llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(chain.get(), llama_sampler_init_top_k(20));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_top_p(0.6f, 1));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.05f, 0.0f, 0.0f));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(chain.get(), llama_sampler_init_dist(42));
    }
    return runCompletion(env, session, input, outputLimit, chain.get(), callback, stats);
}

extern "C" JNIEXPORT void JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Session *>(handle);
}
