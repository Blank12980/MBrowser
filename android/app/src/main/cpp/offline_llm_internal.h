#pragma once

#include <jni.h>
#include <llama.h>

#include <atomic>
#include <chrono>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace mbrowser_llm {

using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;
using Sampler = std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)>;
using Clock = std::chrono::steady_clock;

constexpr int64_t kMaxPromptBytes = 4 * 1024 * 1024;
constexpr int64_t kMaxTokenBuffer = 8 * 1024 * 1024;

struct Session {
    Model model{nullptr, llama_model_free};
    Context context{nullptr, llama_free};
    std::vector<llama_token> cachedTokens;
    std::mutex runMutex;
    std::atomic<bool> cancelled{false};
    std::atomic<bool> closed{false};
    std::atomic<uint64_t> cancelGeneration{0};
};

struct StopCheck {
    JNIEnv *env;
    jobject callback;
    jmethodID activeMethod;
    const std::atomic<bool> *cancelled;
    const std::atomic<bool> *closed;
    const std::atomic<uint64_t> *cancelGeneration;
    uint64_t expectedCancelGeneration;

    bool active() const;
};

struct AbortCheck {
    const StopCheck *stop;
    Clock::time_point next;
    bool aborted = false;
};

struct AbortScope {
    llama_context *context;
    ~AbortScope() { llama_set_abort_callback(context, nullptr, nullptr); }
};

struct StreamEmitter {
    JNIEnv *env;
    jobject sink;
    jmethodID onTokenMethod;

    void emit(const char *bytes, int len, jint generated, jlong ttftMs) const;
};

// Session lifecycle and registry helpers (offline_llm_session.cpp)
void initLlamaOnce();
std::shared_ptr<Session> lookupSession(jlong handle);
jlong openSessionImpl(
    JNIEnv *env,
    const std::string &path,
    jint threads,
    jint ctxSize,
    jint batchSize,
    jboolean kvQuantized,
    jobject callback
);
void cancelSession(jlong handle);
void clearSessionMemory(jlong handle);
void closeSession(jlong handle);
jstring inspectModelJson(JNIEnv *env, const std::string &path);
jstring formatChatString(
    JNIEnv *env,
    jlong handle,
    jobjectArray roles,
    jobjectArray contents,
    jboolean addGenerationPrompt
);

// JNI, string, and sanitization helpers (offline_llm_session.cpp)
StopCheck stopCheck(
    JNIEnv *env,
    jobject callback,
    const std::atomic<bool> *cancelled,
    const std::atomic<bool> *closed = nullptr,
    const std::atomic<uint64_t> *cancelGeneration = nullptr,
    uint64_t expectedCancelGeneration = 0
);
void fail(JNIEnv *env, const char *message);
jstring newUtf8String(JNIEnv *env, const char *data, size_t len);
float sanitizeFloat(float value, float fallback, float lo, float hi);
std::string text(JNIEnv *env, jstring value);
std::string jsonEscape(const std::string &raw);
std::string neutralizeControlMarkers(const std::string &raw);
std::vector<llama_token> tokenizeSafe(const llama_vocab *vocab, const char *data, int size);

// Inference and sampling helpers (offline_llm_inference.cpp)
Sampler buildSamplerChain(
    const llama_vocab *vocab,
    const std::string &grammar,
    float temperature,
    float topP,
    float repeatPenalty
);
Sampler buildTextSamplerChain(const llama_vocab *vocab, float temperature);
jbyteArray runCompletion(
    JNIEnv *env,
    Session &session,
    jbyteArray input,
    int outputLimit,
    llama_sampler *chain,
    jobject callback,
    jlongArray stats,
    jobject tokenSink = nullptr
);

} // namespace mbrowser_llm
