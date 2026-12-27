#include "offline_llm_internal.h"

#include <algorithm>

namespace {

jfieldID findFieldSafe(JNIEnv *env, jclass cls, const char *name, const char *sig) {
    if (!cls) return nullptr;
    jfieldID field = env->GetFieldID(cls, name, sig);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return field;
}

jobject getObjectFieldSafe(JNIEnv *env, jobject obj, jfieldID field) {
    if (!field) return nullptr;
    jobject val = env->GetObjectField(obj, field);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return val;
}

struct StreamBridgeRefs {
    jobject callback = nullptr;
    jobject tokenSink = nullptr;
    jlongArray stats = nullptr;

    void release(JNIEnv *env) const {
        if (callback) env->DeleteLocalRef(callback);
        if (tokenSink) env->DeleteLocalRef(tokenSink);
        if (stats) env->DeleteLocalRef(stats);
    }
};

StreamBridgeRefs extractStreamBridge(JNIEnv *env, jobject bridge) {
    StreamBridgeRefs refs;
    if (!bridge) return refs;
    jclass cls = env->GetObjectClass(bridge);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        cls = nullptr;
    }
    if (cls) {
        jfieldID cbField = findFieldSafe(env, cls, "cancellation", "Lapp/mbrowser/engine/agent/OfflineAgentNative$Cancellation;");
        jfieldID sinkField = findFieldSafe(env, cls, "tokenSink", "Lapp/mbrowser/engine/agent/OfflineAgentNative$TokenSink;");
        jfieldID statsField = findFieldSafe(env, cls, "stats", "[J");
        refs.callback = getObjectFieldSafe(env, bridge, cbField);
        refs.tokenSink = getObjectFieldSafe(env, bridge, sinkField);
        refs.stats = static_cast<jlongArray>(getObjectFieldSafe(env, bridge, statsField));
        env->DeleteLocalRef(cls);
    }
    return refs;
}

jbyteArray runGrammarCompletion(
    JNIEnv *env,
    jlong handle,
    jbyteArray input,
    jstring rules,
    jint outputLimit,
    jobject callback,
    jlongArray stats,
    jobject tokenSink
) {
    auto session = mbrowser_llm::lookupSession(handle);
    if (!session) {
        mbrowser_llm::fail(env, "Локальная модель не открыта");
        return nullptr;
    }
    const auto *vocab = llama_model_get_vocab(session->model.get());
    const std::string grammar = mbrowser_llm::text(env, rules);
    if (grammar.empty()) {
        mbrowser_llm::fail(env, "Не задана схема команд модели");
        return nullptr;
    }
    auto chain = mbrowser_llm::buildSamplerChain(vocab, grammar, 0.0f, 1.0f, 1.0f);
    if (!chain) {
        mbrowser_llm::fail(env, "Не удалось применить схему команд модели");
        return nullptr;
    }
    return mbrowser_llm::runCompletion(env, *session, input, outputLimit, chain.get(), callback, stats, tokenSink);
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_open(
    JNIEnv *env, jobject, jstring file, jint threads, jobject callback
) {
    return mbrowser_llm::openSessionImpl(env, mbrowser_llm::text(env, file), threads, 4096, 512, JNI_TRUE, callback);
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
    return mbrowser_llm::openSessionImpl(
        env, mbrowser_llm::text(env, file), vals[0], vals[1], vals[2], kvQuantized, callback
    );
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_complete(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jstring rules, jobject callback, jlongArray stats
) {
    return runGrammarCompletion(env, handle, input, rules, 400, callback, stats, nullptr);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_completeStreaming(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jstring rules, jobject callback, jobject tokenSink, jlongArray stats
) {
    return runGrammarCompletion(env, handle, input, rules, 640, callback, stats, tokenSink);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_completeStreamingEx(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jstring rules, jfloatArray params, jobject bridge
) {
    auto session = mbrowser_llm::lookupSession(handle);
    if (!session) {
        mbrowser_llm::fail(env, "Локальная модель не открыта");
        return nullptr;
    }
    jfloat pvals[4] = {768.0f, 0.6f, 0.9f, 1.08f};
    if (params && env->GetArrayLength(params) >= 4) {
        env->GetFloatArrayRegion(params, 0, 4, pvals);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    const StreamBridgeRefs refs = extractStreamBridge(env, bridge);
    const auto *vocab = llama_model_get_vocab(session->model.get());
    const std::string grammar = mbrowser_llm::text(env, rules);
    auto chain = mbrowser_llm::buildSamplerChain(vocab, grammar, pvals[1], pvals[2], pvals[3]);
    if (!chain) {
        refs.release(env);
        mbrowser_llm::fail(env, "Не удалось применить схему команд модели");
        return nullptr;
    }
    const int outputLimit = static_cast<int>(mbrowser_llm::sanitizeFloat(pvals[0], 512.0f, 16.0f, 4096.0f));
    jbyteArray out = mbrowser_llm::runCompletion(
        env, *session, input, outputLimit, chain.get(), refs.callback, refs.stats, refs.tokenSink
    );
    refs.release(env);
    return out;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_completeText(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jint maxTokens, jfloat temperature, jobject callback, jlongArray stats
) {
    auto session = mbrowser_llm::lookupSession(handle);
    if (!session) {
        mbrowser_llm::fail(env, "Локальная модель не открыта");
        return nullptr;
    }
    const auto *vocab = llama_model_get_vocab(session->model.get());
    const int outputLimit = std::clamp<int>(maxTokens, 32, 2048);
    auto chain = mbrowser_llm::buildTextSamplerChain(vocab, temperature);
    return mbrowser_llm::runCompletion(env, *session, input, outputLimit, chain.get(), callback, stats);
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_inspectModel(JNIEnv *env, jobject, jstring file) {
    return mbrowser_llm::inspectModelJson(env, mbrowser_llm::text(env, file));
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_formatChat(
    JNIEnv *env, jobject, jlong handle, jobjectArray roles, jobjectArray contents, jboolean addGenerationPrompt
) {
    return mbrowser_llm::formatChatString(env, handle, roles, contents, addGenerationPrompt);
}

extern "C" JNIEXPORT void JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_cancel(JNIEnv *, jobject, jlong handle) {
    mbrowser_llm::cancelSession(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_clearMemory(JNIEnv *, jobject, jlong handle) {
    mbrowser_llm::clearSessionMemory(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_app_mbrowser_engine_agent_OfflineAgentNative_close(JNIEnv *, jobject, jlong handle) {
    mbrowser_llm::closeSession(handle);
}
