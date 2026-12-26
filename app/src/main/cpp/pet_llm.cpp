// The pet's language model, run by llama.cpp. One model, one context, one reply at a time, from one thread;
// only stop() may be called from another.
//
// Nothing here ever logs: llama.cpp's and ggml's own logs are switched off before anything loads, because
// prompts and replies hold the couple's nicknames and words. Text crosses JNI as UTF-8 bytes, because JNI's
// string functions use "modified UTF-8", which mangles the emoji in the grammar and the replies.

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

namespace {

void quiet(ggml_log_level, const char *, void *) {}

struct Pet {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    llama_batch_ext *batch = nullptr;
    int32_t n_batch = 0;
    // The system part of the prompt, kept in the KV cache between replies so only the event is read each time.
    std::vector<llama_token> cached;
    std::vector<llama_token_data> cur;
    std::atomic<bool> stop{false};
    // The last reply's timing: tokens read and written, and how long each took. Counts only, never text.
    int64_t n_prompt = 0, t_prompt_us = 0, n_reply = 0, t_reply_us = 0;
    bool was_cached = false;
    // Live progress, read from another thread to tell slow from stuck: the step, tokens written so far, and the last
    // sign of life (each step, and every time llama.cpp checks for a stop while computing). Never text.
    std::atomic<int> phase{0};
    std::atomic<int> made{0};
    std::atomic<int64_t> beat_us{0};
};

// Steps, for progress(): what generate() is doing right now.
enum Phase { IDLE = 0, TOKENIZE = 1, SYSTEM = 2, PROMPT = 3, SAMPLE = 4, DECODE = 5 };

void mark(Pet &p, Phase phase) {
    p.phase = phase;
    p.beat_us = ggml_time_us();
}

std::string text(JNIEnv *env, jbyteArray a) {
    const jsize n = env->GetArrayLength(a);
    std::string s(n, '\0');
    env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte *>(s.data()));
    return s;
}

// Best effort: the couple's words shouldn't linger in freed memory.
template <typename T> void wipe(T &v) {
    volatile auto *p = reinterpret_cast<volatile unsigned char *>(v.data());
    for (size_t i = 0; i < v.size() * sizeof(v[0]); i++) p[i] = 0;
    v.clear();
}

std::vector<llama_token> tokenize(const Pet &p, const std::string &s, bool first) {
    // parse_special: <|im_start|> and <|im_end|> must become their own tokens, not plain text.
    const int32_t n = -llama_tokenize(p.vocab, s.data(), (int32_t) s.size(), nullptr, 0, first, true);
    std::vector<llama_token> out(std::max(n, 0));
    if (n <= 0 || llama_tokenize(p.vocab, s.data(), (int32_t) s.size(), out.data(), n, first, true) < 0) out.clear();
    return out;
}

bool feed(Pet &p, const std::vector<llama_token> &tokens, llama_pos start, bool logits) {
    for (size_t i = 0; i < tokens.size(); i += p.n_batch) {
        llama_batch_ext_clear(p.batch);
        const size_t n = std::min((size_t) p.n_batch, tokens.size() - i);
        for (size_t j = 0; j < n; j++) {
            const int32_t idx = llama_batch_ext_add_token(p.batch, 0, tokens[i + j]);
            if (idx < 0) return false;
            const llama_pos pos = start + (llama_pos) (i + j);
            llama_batch_ext_set_pos(p.batch, idx, &pos);
            if (logits && i + j == tokens.size() - 1) llama_batch_ext_set_output_logits(p.batch, idx, true);
        }
        if (llama_process(p.ctx, LLAMA_PROCESS_TYPE_DECODE, p.batch) != 0) return false;
    }
    return true;
}

// Samples without the grammar first and only checks the one token it picked; the grammar runs over the whole
// vocabulary (150k tokens) only when that token doesn't fit. Same as llama.cpp's own sampler.
llama_token sample(Pet &p, llama_sampler *chain, llama_sampler *grammar) {
    const float *logits = llama_get_logits_ith(p.ctx, -1);
    if (!logits) return LLAMA_TOKEN_NULL;
    const int32_t n_vocab = llama_vocab_n_tokens(p.vocab);
    auto all = [&] {
        p.cur.resize(n_vocab);
        for (llama_token t = 0; t < n_vocab; t++) p.cur[t] = {t, logits[t], 0.0f};
        return llama_token_data_array{p.cur.data(), p.cur.size(), -1, false};
    };
    auto arr = all();
    llama_sampler_apply(chain, &arr);
    if (arr.selected < 0) return LLAMA_TOKEN_NULL;
    const llama_token id = arr.data[arr.selected].id;
    llama_token_data one{id, 1.0f, 0.0f};
    llama_token_data_array single{&one, 1, -1, false};
    llama_sampler_apply(grammar, &single);
    if (single.data[0].logit != -INFINITY) return id;

    arr = all();
    llama_sampler_apply(grammar, &arr);
    llama_sampler_apply(chain, &arr);
    return arr.selected < 0 ? LLAMA_TOKEN_NULL : arr.data[arr.selected].id;
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL Java_app_pocketcalc_pet_Llama_init(JNIEnv *env, jobject, jstring libDir) {
    llama_log_set(quiet, nullptr);
    ggml_log_set(quiet, nullptr);
    const char *dir = env->GetStringUTFChars(libDir, nullptr);
    ggml_backend_load_all_from_path(dir);
    env->ReleaseStringUTFChars(libDir, dir);
    llama_backend_init();
}

/**
 * [mode]: 0 llama.cpp's choice, 1 memory-mapped from the file, 2 read fully into RAM. [nThreads] write the reply,
 * [nThreadsBatch] read the prompt: reading is compute-bound and gains from more cores, writing waits on memory.
 */
JNIEXPORT jlong JNICALL Java_app_pocketcalc_pet_Llama_load(
        JNIEnv *env, jobject, jstring path, jint nCtx, jint nThreads, jint nThreadsBatch, jint mode) {
    auto *p = new Pet();
    const char *file = env->GetStringUTFChars(path, nullptr);
    llama_model_params modelParams = llama_model_default_params();
    if (mode == 1) modelParams.load_mode = LLAMA_LOAD_MODE_MMAP;
    if (mode == 2) modelParams.load_mode = LLAMA_LOAD_MODE_NONE;
    p->model = llama_model_load_from_file(file, modelParams);
    env->ReleaseStringUTFChars(path, file);
    if (!p->model) {
        delete p;
        return 0;
    }
    llama_context_params params = llama_context_default_params();
    params.n_ctx = nCtx;
    params.n_batch = nCtx;
    params.n_ubatch = nCtx;
    params.n_seq_max = 1;
    params.n_threads = nThreads;
    params.n_threads_batch = nThreadsBatch;
    params.no_perf = true;
    // Checked between steps of every computation: also the heartbeat that tells slow from stuck.
    params.abort_callback = [](void *data) {
        auto *p = static_cast<Pet *>(data);
        p->beat_us = ggml_time_us();
        return p->stop.load();
    };
    params.abort_callback_data = p;
    p->ctx = llama_init_from_model(p->model, params);
    if (!p->ctx) {
        llama_model_free(p->model);
        delete p;
        return 0;
    }
    p->vocab = llama_model_get_vocab(p->model);
    p->n_batch = nCtx;
    p->batch = llama_batch_ext_init(p->ctx);
    return reinterpret_cast<jlong>(p);
}

/**
 * One reply. [prefix] is the system part of the prompt (cached between calls), [rest] the event and the
 * assistant header. Returns the raw reply as UTF-8, or null if it failed, was stopped or didn't finish.
 * It never clears the stop flag itself: the caller does that with stop(false) before deciding to generate,
 * so a stop that arrives in between still counts.
 *
 * [partial] (a Llama.Partial, or null) is handed the reply so far, as UTF-8, after every token, on this thread;
 * when it answers false the reply ends there (and null is returned).
 */
JNIEXPORT jbyteArray JNICALL Java_app_pocketcalc_pet_Llama_generate(
        JNIEnv *env, jobject, jlong handle, jbyteArray jprefix, jbyteArray jrest, jbyteArray jgrammar,
        jint seed, jfloat temp, jfloat topP, jint topK, jfloat minP, jint maxTokens, jobject partial) {
    Pet &p = *reinterpret_cast<Pet *>(handle);
    if (p.stop) return nullptr;
    jmethodID onText = partial ? env->GetMethodID(env->GetObjectClass(partial), "onText", "([B)Z") : nullptr;
    if (partial && !onText) {
        env->ExceptionClear();
        return nullptr;
    }
    p.made = 0;
    mark(p, TOKENIZE);
    std::string prefix = text(env, jprefix), rest = text(env, jrest);
    const std::string grammarText = text(env, jgrammar);
    std::vector<llama_token> sys = tokenize(p, prefix, true), user = tokenize(p, rest, false);
    wipe(prefix);
    wipe(rest);
    llama_memory_t mem = llama_get_memory(p.ctx);
    std::string out;
    bool done = false;
    llama_sampler *grammar = nullptr, *chain = nullptr;
    int64_t t0 = 0;
    p.n_prompt = p.t_prompt_us = p.n_reply = p.t_reply_us = 0;
    p.was_cached = sys == p.cached;

    if (sys.empty() || user.empty() || sys.size() + user.size() + maxTokens > llama_n_ctx(p.ctx)) goto end;
    t0 = ggml_time_us();
    if (sys != p.cached) {
        mark(p, SYSTEM);
        llama_memory_clear(mem, true);
        p.cached.clear();
        if (!feed(p, sys, 0, false)) goto end;
        p.cached = sys;
        p.n_prompt += (int64_t) sys.size();
    }
    llama_memory_seq_rm(mem, 0, (llama_pos) sys.size(), -1);
    mark(p, PROMPT);
    if (!feed(p, user, (llama_pos) sys.size(), true)) goto end;
    p.n_prompt += (int64_t) user.size();
    p.t_prompt_us = ggml_time_us() - t0;
    t0 = ggml_time_us();

    grammar = llama_sampler_init_grammar(p.vocab, grammarText.c_str(), "root");
    if (!grammar) goto end;
    // Temperature before top-p, as in transformers' generate(), which the model was tuned with.
    chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(chain, llama_sampler_init_temp(temp));
    if (topK > 0) llama_sampler_chain_add(chain, llama_sampler_init_top_k(topK));
    if (topP < 1.0f) llama_sampler_chain_add(chain, llama_sampler_init_top_p(topP, 1));
    if (minP > 0.0f) llama_sampler_chain_add(chain, llama_sampler_init_min_p(minP, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_dist((uint32_t) seed));

    {
        llama_pos pos = (llama_pos) (sys.size() + user.size());
        for (int i = 0; i < maxTokens && !p.stop; i++) {
            p.made = i;
            mark(p, SAMPLE);
            const llama_token id = sample(p, chain, grammar);
            if (id == LLAMA_TOKEN_NULL) break;
            if (llama_vocab_is_eog(p.vocab, id)) {
                done = true;
                break;
            }
            llama_sampler_accept(grammar, id);
            char piece[256];
            const int32_t n = llama_token_to_piece(p.vocab, id, piece, sizeof piece, 0, false);
            if (n < 0) break;
            out.append(piece, n);
            p.n_reply++;
            if (onText) {
                jbyteArray soFar = env->NewByteArray((jsize) out.size());
                if (!soFar) break;
                env->SetByteArrayRegion(soFar, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
                const jboolean more = env->CallBooleanMethod(partial, onText, soFar);
                env->DeleteLocalRef(soFar);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    break;
                }
                if (!more) break;
            }
            mark(p, DECODE);
            if (!feed(p, {id}, pos++, true)) break;
        }
        p.t_reply_us = ggml_time_us() - t0;
    }

end:
    mark(p, IDLE);
    if (chain) llama_sampler_free(chain);
    if (grammar) llama_sampler_free(grammar);
    // Keep only the system prompt: this event and reply leave the cache.
    if (p.cached.empty()) llama_memory_clear(mem, true);
    else llama_memory_seq_rm(mem, 0, (llama_pos) p.cached.size(), -1);
    wipe(user);
    wipe(p.cur);
    if (!done || p.stop) {
        wipe(out);
        return nullptr;
    }
    jbyteArray result = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(result, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    wipe(out);
    return result;
}

JNIEXPORT void JNICALL Java_app_pocketcalc_pet_Llama_stop(JNIEnv *, jobject, jlong handle, jboolean stop) {
    reinterpret_cast<Pet *>(handle)->stop = stop;
}

JNIEXPORT void JNICALL Java_app_pocketcalc_pet_Llama_free(JNIEnv *, jobject, jlong handle) {
    auto *p = reinterpret_cast<Pet *>(handle);
    llama_memory_clear(llama_get_memory(p->ctx), true);
    llama_batch_ext_free(p->batch);
    llama_free(p->ctx);
    llama_model_free(p->model);
    wipe(p->cached);
    delete p;
}

/** The last reply's [prompt tokens, prompt µs, reply tokens, reply µs, system prompt was cached (0/1)]. */
JNIEXPORT jlongArray JNICALL Java_app_pocketcalc_pet_Llama_stats(JNIEnv *env, jobject, jlong handle) {
    const Pet &p = *reinterpret_cast<Pet *>(handle);
    const jlong v[] = {p.n_prompt, p.t_prompt_us, p.n_reply, p.t_reply_us, p.was_cached ? 1 : 0};
    jlongArray out = env->NewLongArray(5);
    env->SetLongArrayRegion(out, 0, 5, v);
    return out;
}

/** Live progress: [step (see Phase), tokens written so far, ms since the last sign of life]. Any thread. */
JNIEXPORT jlongArray JNICALL Java_app_pocketcalc_pet_Llama_progress(JNIEnv *env, jobject, jlong handle) {
    const Pet &p = *reinterpret_cast<Pet *>(handle);
    const jlong v[] = {p.phase.load(), p.made.load(), (ggml_time_us() - p.beat_us.load()) / 1000};
    jlongArray out = env->NewLongArray(3);
    env->SetLongArrayRegion(out, 0, 3, v);
    return out;
}

/** CPU features llama.cpp found, for the benchmark report. Holds no user data. */
JNIEXPORT jstring JNICALL Java_app_pocketcalc_pet_Llama_systemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

}  // extern "C"
