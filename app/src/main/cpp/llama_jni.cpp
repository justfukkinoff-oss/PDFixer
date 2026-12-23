// JNI bridge that runs a local GGUF text model with llama.cpp.
//
// One model and one context stay loaded while the process lives, so a fix with
// several parts loads the model only once. Generation is serialized by one
// mutex. Tokens stream back to Kotlin as complete UTF-8 byte chunks.

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <cstring>
#include <ctime>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "PDFixerLlama"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

std::mutex g_mutex;
llama_model * g_model = nullptr;
llama_context * g_ctx = nullptr;
std::string g_model_path;
int g_model_ctx = 0;
bool g_backend_ready = false;
std::string g_last_error;

void quiet_log(ggml_log_level level, const char * text, void * /* user_data */) {
    if (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN) {
        LOGW("%s", text == nullptr ? "" : text);
    }
}

void free_loaded() {
    if (g_ctx != nullptr) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_model_path.clear();
    g_model_ctx = 0;
}

void ensure_backend() {
    if (g_backend_ready) return;
    llama_log_set(quiet_log, nullptr);
    llama_backend_init();
    g_backend_ready = true;
}

// Returns the byte count of the longest complete UTF-8 prefix of s.
size_t valid_utf8_prefix(const std::string & s) {
    size_t i = 0;
    size_t last = 0;
    while (i < s.size()) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        size_t len = 0;
        if (c < 0x80) {
            len = 1;
        } else if ((c >> 5) == 0x06) {
            len = 2;
        } else if ((c >> 4) == 0x0E) {
            len = 3;
        } else if ((c >> 3) == 0x1E) {
            len = 4;
        } else {
            // Invalid leading byte: skip it so a broken sequence cannot block output.
            ++i;
            last = i;
            continue;
        }
        if (i + len > s.size()) break;
        i += len;
        last = i;
    }
    return last;
}

struct Sink {
    JNIEnv * env = nullptr;
    jobject obj = nullptr;
    jmethodID on_token = nullptr;
    jmethodID is_cancelled = nullptr;
    bool failed = false;

    Sink(JNIEnv * e, jobject o) : env(e), obj(o) {
        jclass cls = env->GetObjectClass(obj);
        if (cls == nullptr) {
            failed = true;
            return;
        }
        on_token = env->GetMethodID(cls, "onToken", "([B)V");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            failed = true;
        }
        is_cancelled = env->GetMethodID(cls, "isCancelled", "()Z");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            failed = true;
        }
        env->DeleteLocalRef(cls);
    }

    bool cancelled() {
        if (failed) return true;
        if (is_cancelled == nullptr) return true;
        const jboolean value = env->CallBooleanMethod(obj, is_cancelled);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            failed = true;
            return true;
        }
        return value == JNI_TRUE;
    }

    void emit(const char * data, size_t len) {
        if (failed || len == 0 || on_token == nullptr) return;
        jbyteArray arr = env->NewByteArray(static_cast<jsize>(len));
        if (arr == nullptr) {
            env->ExceptionClear();
            failed = true;
            return;
        }
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte *>(data));
        env->CallVoidMethod(obj, on_token, arr);
        env->DeleteLocalRef(arr);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            failed = true;
        }
    }
};

std::string build_prompt(llama_model * model, const std::string & system, const std::string & user) {
    llama_chat_message msgs[2];
    size_t count = 0;
    if (!system.empty()) {
        msgs[count].role = "system";
        msgs[count].content = system.c_str();
        ++count;
    }
    msgs[count].role = "user";
    msgs[count].content = user.c_str();
    ++count;

    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl != nullptr && tmpl[0] != '\0') {
        size_t estimate = 2 * (system.size() + user.size()) + 512;
        std::vector<char> buf(estimate);
        int32_t need = llama_chat_apply_template(
            tmpl, msgs, count, true, buf.data(), static_cast<int32_t>(buf.size()));
        if (need > 0) {
            if (static_cast<size_t>(need) > buf.size()) {
                buf.resize(static_cast<size_t>(need));
                need = llama_chat_apply_template(
                    tmpl, msgs, count, true, buf.data(), static_cast<int32_t>(buf.size()));
            }
            if (need > 0 && static_cast<size_t>(need) <= buf.size()) {
                return std::string(buf.data(), static_cast<size_t>(need));
            }
        }
    }

    // Fallback for GGUF files without a chat template.
    std::string out;
    if (!system.empty()) {
        out += "<|im_start|>system\n";
        out += system;
        out += "<|im_end|>\n";
    }
    out += "<|im_start|>user\n";
    out += user;
    out += "<|im_end|>\n<|im_start|>assistant\n";
    return out;
}

int load_model_locked(const std::string & path, int n_ctx, int n_threads) {
    ensure_backend();
    if (g_model != nullptr && g_ctx != nullptr && g_model_path == path && g_model_ctx == n_ctx) {
        return 0;
    }
    free_loaded();

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    llama_model * model = llama_model_load_from_file(path.c_str(), model_params);
    if (model == nullptr) {
        g_last_error = "Could not load the local model. The file may be damaged, or the phone needs more free memory. Close other apps and try again.";
        return -1;
    }

    const int train_ctx = llama_model_n_ctx_train(model);
    int use_ctx = n_ctx;
    if (train_ctx > 0 && use_ctx > train_ctx) use_ctx = train_ctx;
    if (use_ctx < 512) use_ctx = 512;

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(use_ctx);
    ctx_params.n_batch = 512;
    ctx_params.n_ubatch = 512;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;
    ctx_params.no_perf = true;

    llama_context * ctx = llama_init_from_model(model, ctx_params);
    if (ctx == nullptr) {
        llama_model_free(model);
        g_last_error = "Could not start the local model. Close other apps to free memory and try again.";
        return -1;
    }
    g_model = model;
    g_ctx = ctx;
    g_model_path = path;
    g_model_ctx = n_ctx;
    return 0;
}

int generate_locked(
    const std::string & model_path,
    const std::string & system_prompt,
    const std::string & user_prompt,
    int n_ctx,
    int max_tokens,
    float temperature,
    float top_p,
    int top_k,
    int n_threads,
    Sink & sink) {
    g_last_error.clear();
    if (model_path.empty()) {
        g_last_error = "No local model file was selected.";
        return -1;
    }
    if (load_model_locked(model_path, n_ctx, n_threads) != 0) {
        return -1;
    }
    if (sink.failed) {
        g_last_error = "The local model callback failed to start.";
        return -4;
    }

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    const std::string prompt = build_prompt(g_model, system_prompt, user_prompt);
    int32_t n_prompt = -llama_tokenize(
        vocab, prompt.data(), static_cast<int32_t>(prompt.size()), nullptr, 0, false, true);
    if (n_prompt <= 0) {
        g_last_error = "The local model could not read the prompt.";
        return -4;
    }
    const int ctx_size = static_cast<int>(llama_n_ctx(g_ctx));
    if (n_prompt + 32 > ctx_size) {
        g_last_error = "The text is longer than the local model's context window (" +
            std::to_string(ctx_size) + " tokens).";
        return -2;
    }
    std::vector<llama_token> prompt_tokens(static_cast<size_t>(n_prompt));
    if (llama_tokenize(
            vocab, prompt.data(), static_cast<int32_t>(prompt.size()),
            prompt_tokens.data(), n_prompt, false, true) < 0) {
        g_last_error = "The local model could not read the prompt.";
        return -4;
    }

    int n_predict = max_tokens;
    const int room = ctx_size - n_prompt;
    if (n_predict > room) n_predict = room;
    if (n_predict < 16) {
        g_last_error = "The text leaves no room for an answer in the local model's context window.";
        return -2;
    }

    llama_memory_clear(llama_get_memory(g_ctx), true);

    llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
    sampler_params.no_perf = true;
    llama_sampler * sampler = llama_sampler_chain_init(sampler_params);
    if (sampler == nullptr) {
        g_last_error = "Could not start the local sampler.";
        return -3;
    }
    if (temperature <= 0.01f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(top_k));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(top_p, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(static_cast<uint32_t>(std::time(nullptr))));
    }

    llama_batch_ext * batch = llama_batch_ext_init(g_ctx);
    if (batch == nullptr) {
        llama_sampler_free(sampler);
        g_last_error = "Could not allocate a local batch.";
        return -3;
    }

    int status = 0;
    const int n_batch = 512;
    for (int start = 0; start < n_prompt && status == 0; start += n_batch) {
        if (sink.cancelled()) {
            status = 2;
            break;
        }
        const int count = std::min(n_batch, n_prompt - start);
        llama_batch_ext_clear(batch);
        for (int i = 0; i < count; ++i) {
            const int32_t idx = llama_batch_ext_add_token(batch, 0, prompt_tokens[static_cast<size_t>(start + i)]);
            if (idx < 0) {
                status = -3;
                g_last_error = "Could not prepare the prompt tokens.";
                break;
            }
            const llama_pos pos = start + i;
            llama_batch_ext_set_pos(batch, idx, &pos);
        }
        if (status != 0) break;
        llama_batch_ext_set_output_logits(batch, count - 1, true);
        const int32_t rc = llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
        if (rc != 0) {
            status = rc == 1 ? -2 : -3;
            g_last_error = rc == 1
                ? "The phone ran out of room for the local model context. Try a shorter text."
                : "The local model could not process the text (code " + std::to_string(rc) + ").";
        }
    }

    std::string pending;
    int written = 0;
    llama_pos pos = n_prompt;
    while (status == 0) {
        if (sink.cancelled()) {
            status = 2;
            break;
        }
        const llama_token id = llama_sampler_sample(sampler, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) {
            status = 0;
            break;
        }
        char piece[256];
        const int32_t n_piece = llama_token_to_piece(vocab, id, piece, sizeof(piece), 0, true);
        if (n_piece > 0) {
            pending.append(piece, static_cast<size_t>(n_piece));
            const size_t complete = valid_utf8_prefix(pending);
            if (complete > 0) {
                sink.emit(pending.data(), complete);
                pending.erase(0, complete);
            }
            if (sink.failed) {
                status = 2;
                break;
            }
        }
        written += 1;
        if (written >= n_predict) {
            status = 1;
            break;
        }
        if (sink.cancelled()) {
            status = 2;
            break;
        }
        llama_batch_ext_clear(batch);
        const int32_t idx = llama_batch_ext_add_token(batch, 0, id);
        if (idx < 0) {
            status = -3;
            g_last_error = "Could not add a generated token.";
            break;
        }
        llama_batch_ext_set_pos(batch, idx, &pos);
        llama_batch_ext_set_output_logits(batch, 0, true);
        const int32_t rc = llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
        if (rc != 0) {
            status = -3;
            g_last_error = "The local model stopped with an error (code " + std::to_string(rc) + ").";
            break;
        }
        pos += 1;
    }

    if (!pending.empty() && status != 2) {
        sink.emit(pending.data(), pending.size());
    }
    llama_batch_ext_free(batch);
    llama_sampler_free(sampler);
    if (status == 2 && g_last_error.empty()) {
        g_last_error.clear();
    }
    return status;
}

jstring to_jstring(JNIEnv * env, const std::string & value) {
    return env->NewStringUTF(value.c_str());
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_pdfixer_app_localai_LocalLlama_nativeGenerate(
    JNIEnv * env,
    jclass /* clazz */,
    jstring model_path,
    jstring system_prompt,
    jstring user_prompt,
    jint n_ctx,
    jint max_tokens,
    jfloat temperature,
    jfloat top_p,
    jint top_k,
    jint n_threads,
    jobject sink_obj) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (sink_obj == nullptr || model_path == nullptr || system_prompt == nullptr || user_prompt == nullptr) {
        g_last_error = "The local model request was incomplete.";
        return -4;
    }
    const char * path_chars = env->GetStringUTFChars(model_path, nullptr);
    const char * system_chars = env->GetStringUTFChars(system_prompt, nullptr);
    const char * user_chars = env->GetStringUTFChars(user_prompt, nullptr);
    if (path_chars == nullptr || system_chars == nullptr || user_chars == nullptr) {
        if (path_chars != nullptr) env->ReleaseStringUTFChars(model_path, path_chars);
        if (system_chars != nullptr) env->ReleaseStringUTFChars(system_prompt, system_chars);
        if (user_chars != nullptr) env->ReleaseStringUTFChars(user_prompt, user_chars);
        g_last_error = "The phone ran low on memory while starting the local model.";
        return -1;
    }
    std::string path_str(path_chars);
    std::string system_str(system_chars);
    std::string user_str(user_chars);
    env->ReleaseStringUTFChars(model_path, path_chars);
    env->ReleaseStringUTFChars(system_prompt, system_chars);
    env->ReleaseStringUTFChars(user_prompt, user_chars);

    Sink sink(env, sink_obj);
    return generate_locked(
        path_str,
        system_str,
        user_str,
        static_cast<int>(n_ctx),
        static_cast<int>(max_tokens),
        static_cast<float>(temperature),
        static_cast<float>(top_p),
        static_cast<int>(top_k),
        static_cast<int>(n_threads),
        sink);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pdfixer_app_localai_LocalLlama_nativeLastError(
    JNIEnv * env,
    jclass /* clazz */) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return to_jstring(env, g_last_error);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pdfixer_app_localai_LocalLlama_nativeFree(
    JNIEnv * /* env */,
    jclass /* clazz */) {
    std::lock_guard<std::mutex> lock(g_mutex);
    free_loaded();
}
