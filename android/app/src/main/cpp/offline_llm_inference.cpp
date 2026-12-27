#include "offline_llm_internal.h"

#include <algorithm>
#include <cmath>

namespace mbrowser_llm {

namespace {
jlong elapsedMs(Clock::time_point from, Clock::time_point to) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(to - from).count();
}

bool shouldAbort(void *data) {
    auto *check = static_cast<AbortCheck *>(data);
    if (check->aborted) return true;
    const auto now = Clock::now();
    if (now < check->next) return false;
    check->next = now + std::chrono::milliseconds(50);
    check->aborted = !check->stop->active();
    return check->aborted;
}

void report(
    JNIEnv *env,
    jlongArray stats,
    jlong promptTokens,
    jlong outputTokens,
    jlong prefillMs,
    jlong firstTokenMs,
    jlong totalMs
) {
    if (!stats || env->GetArrayLength(stats) < 5) return;
    const jlong values[5] = {promptTokens, outputTokens, prefillMs, firstTokenMs, totalMs};
    env->SetLongArrayRegion(stats, 0, 5, values);
}

StreamEmitter makeStreamEmitter(JNIEnv *env, jobject sink) {
    if (!sink) return {env, nullptr, nullptr};
    jclass cls = env->GetObjectClass(sink);
    jmethodID method = cls ? env->GetMethodID(cls, "onToken", "([BIJ)V") : nullptr;
    if (cls) env->DeleteLocalRef(cls);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return {env, sink, method};
}

int preparePrefixCache(Session &session, llama_memory_t mem, const std::vector<llama_token> &tokens, int count) {
    int commonLen = 0;
    const int maxCommon = std::min(static_cast<int>(session.cachedTokens.size()), std::max(0, count - 1));
    while (commonLen < maxCommon && session.cachedTokens[commonLen] == tokens[commonLen]) {
        ++commonLen;
    }
    if (commonLen > 0) {
        if (!llama_memory_seq_rm(mem, 0, commonLen, -1)) {
            llama_memory_clear(mem, true);
            commonLen = 0;
        }
    } else {
        llama_memory_clear(mem, true);
    }
    session.cachedTokens.clear();
    return commonLen;
}

bool decodePromptBatches(
    JNIEnv *env,
    Session &session,
    llama_memory_t mem,
    std::vector<llama_token> &tokens,
    int commonLen,
    int count,
    const StopCheck &stop,
    const AbortCheck &abortCheck
) {
    const int batchCap = std::max(64, static_cast<int>(llama_n_batch(session.context.get())));
    for (int offset = commonLen; offset < count; offset += batchCap) {
        if (!stop.active()) {
            llama_memory_clear(mem, true);
            return false;
        }
        auto batch = llama_batch_get_one(tokens.data() + offset, std::min(batchCap, count - offset));
        const int status = llama_decode(session.context.get(), batch);
        if (abortCheck.aborted
            || session.closed.load(std::memory_order_acquire)
            || session.cancelled.load(std::memory_order_acquire)) {
            llama_memory_clear(mem, true);
            return false;
        }
        if (status != 0) {
            llama_memory_clear(mem, true);
            fail(env, "Не удалось обработать контекст локальной модели");
            return false;
        }
    }
    return true;
}
} // namespace

void StreamEmitter::emit(const char *bytes, int len, jint generated, jlong ttftMs) const {
    if (!sink || !onTokenMethod || len <= 0) return;
    jbyteArray arr = env->NewByteArray(len);
    if (!arr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte *>(bytes));
    env->CallVoidMethod(sink, onTokenMethod, arr, generated, ttftMs);
    env->DeleteLocalRef(arr);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

Sampler buildSamplerChain(
    const llama_vocab *vocab,
    const std::string &grammar,
    float temperature,
    float topP,
    float repeatPenalty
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

Sampler buildTextSamplerChain(const llama_vocab *vocab, float temperature) {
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
    return chain;
}

jbyteArray runCompletion(
    JNIEnv *env,
    Session &session,
    jbyteArray input,
    int outputLimit,
    llama_sampler *chain,
    jobject callback,
    jlongArray stats,
    jobject tokenSink
) {
    if (!input) {
        fail(env, "Пустой запрос для локальной модели");
        return nullptr;
    }
    const uint64_t entryCancelGen = session.cancelGeneration.load(std::memory_order_acquire);
    std::lock_guard<std::mutex> runLock(session.runMutex);
    // Preserve any cancel() or close() that arrived while waiting for runMutex.
    if (session.closed.load(std::memory_order_acquire)
        || session.cancelGeneration.load(std::memory_order_acquire) != entryCancelGen) {
        if (session.context) {
            auto *mem = llama_get_memory(session.context.get());
            if (mem) llama_memory_clear(mem, true);
        }
        session.cachedTokens.clear();
        return nullptr;
    }
    session.cancelled.store(false, std::memory_order_release);
    const auto started = Clock::now();
    const auto stop = stopCheck(
        env, callback, &session.cancelled, &session.closed, &session.cancelGeneration, entryCancelGen
    );
    if (!stop.active()) return nullptr;
    const auto emitter = makeStreamEmitter(env, tokenSink);
    const auto *vocab = llama_model_get_vocab(session.model.get());
    const auto size = env->GetArrayLength(input);
    if (size <= 0) {
        fail(env, "Пустой запрос для локальной модели");
        return nullptr;
    }
    if (static_cast<int64_t>(size) > kMaxPromptBytes) {
        fail(env, "Запрос для локальной модели превышает допустимый размер");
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
    if (count >= nCtx) {
        report(env, stats, count, 0, 0, 0, elapsedMs(started, Clock::now()));
        return env->NewByteArray(0);
    }
    const int effectiveOutputLimit = std::min(std::max(1, outputLimit), nCtx - count);
    AbortCheck abortCheck{&stop, Clock::now()};
    llama_set_abort_callback(session.context.get(), shouldAbort, &abortCheck);
    const AbortScope abortScope{session.context.get()};
    auto *mem = llama_get_memory(session.context.get());
    const int commonLen = preparePrefixCache(session, mem, tokens, count);
    if (!decodePromptBatches(env, session, mem, tokens, commonLen, count, stop, abortCheck)) {
        return nullptr;
    }
    const jlong prefillMs = elapsedMs(started, Clock::now());
    jlong firstTokenMs = 0;
    int generated = 0;
    std::string completed;
    std::vector<llama_token> newTokens(tokens.begin(), tokens.begin() + count);
    for (int step = 0; step < effectiveOutputLimit; ++step) {
        if (!stop.active()) {
            llama_memory_clear(mem, true);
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
                llama_memory_clear(mem, true);
                fail(env, "Локальная модель вернула слишком длинный токен");
                return nullptr;
            }
        }
        completed.append(piecePtr, static_cast<size_t>(length));
        emitter.emit(piecePtr, length, generated, firstTokenMs);
        if (step + 1 >= effectiveOutputLimit) break;
        const int status = llama_decode(session.context.get(), llama_batch_get_one(&token, 1));
        if (abortCheck.aborted
            || session.closed.load(std::memory_order_acquire)
            || session.cancelled.load(std::memory_order_acquire)) {
            llama_memory_clear(mem, true);
            return nullptr;
        }
        if (status != 0) {
            llama_memory_clear(mem, true);
            fail(env, "Не удалось завершить ответ локальной модели");
            return nullptr;
        }
        newTokens.push_back(token);
    }
    if (session.closed.load(std::memory_order_acquire)) {
        llama_memory_clear(mem, true);
        return nullptr;
    }
    session.cachedTokens = std::move(newTokens);
    report(env, stats, count, generated, prefillMs, firstTokenMs, elapsedMs(started, Clock::now()));
    auto result = env->NewByteArray(static_cast<jsize>(completed.size()));
    if (result) {
        env->SetByteArrayRegion(
            result,
            0,
            static_cast<jsize>(completed.size()),
            reinterpret_cast<const jbyte *>(completed.data())
        );
    }
    return result;
}

} // namespace mbrowser_llm
