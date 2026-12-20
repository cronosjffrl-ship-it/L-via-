// Ponte entre o app (Java) e o llama.cpp, que roda o modelo de IA no celular.
#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include "llama.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "Livia", __VA_ARGS__)

static llama_model *g_model = nullptr;
static llama_context *g_ctx = nullptr;
static volatile bool g_stop = false;
static const int N_CTX = 4096;
static std::vector<llama_token> g_cached; // o que já está "lido" na memória do modelo

// Tamanho do maior pedaço do texto que já forma caracteres UTF-8 completos.
static size_t utf8_prefix(const std::string &s) {
    size_t i = 0, n = s.size();
    while (i < n) {
        unsigned char c = (unsigned char) s[i];
        size_t len = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 1;
        if (i + len > n) break;
        i += len;
    }
    return i;
}

static void emit(JNIEnv *env, jobject cb, jmethodID mid, const std::string &text) {
    if (text.empty()) return;
    jbyteArray arr = env->NewByteArray((jsize) text.size());
    env->SetByteArrayRegion(arr, 0, (jsize) text.size(), (const jbyte *) text.data());
    env->CallVoidMethod(cb, mid, arr);
    env->DeleteLocalRef(arr);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_livia_app_Llama_load(JNIEnv *env, jclass, jstring path, jint threads, jstring libDir) {
    if (g_ctx) return JNI_TRUE;
    // Tenta as versões do motor da mais nova para a mais antiga; o próprio ggml recusa
    // as que o processador não suporta. libDir aponta para "base.apk!/lib/arm64-v8a/".
    const char *dir = env->GetStringUTFChars(libDir, nullptr);
    const char *variants[] = {"android_armv8.6_1", "android_armv8.2_2", "android_armv8.2_1", "android_armv8.0_1"};
    for (const char *v : variants) {
        std::string path = std::string(dir) + "libggml-cpu-" + v + ".so";
        if (ggml_backend_load(path.c_str())) { LOG("motor escolhido: %s", v); break; }
    }
    env->ReleaseStringUTFChars(libDir, dir);
    if (ggml_backend_dev_count() == 0) { LOG("nenhum motor compatível"); return JNI_FALSE; }
    llama_backend_init();
    const char *p = env->GetStringUTFChars(path, nullptr);
    llama_model_params mp = llama_model_default_params();
    g_model = llama_model_load_from_file(p, mp);
    env->ReleaseStringUTFChars(path, p);
    if (!g_model) { LOG("falha ao carregar o modelo"); return JNI_FALSE; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = N_CTX;
    cp.n_batch = 512;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    g_ctx = llama_init_from_model(g_model, cp);
    return g_ctx ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_livia_app_Llama_stop(JNIEnv *, jclass) { g_stop = true; }

extern "C" JNIEXPORT jint JNICALL
Java_com_livia_app_Llama_generate(JNIEnv *env, jclass, jbyteArray promptBytes, jint maxTokens, jobject cb) {
    if (!g_ctx) return -1;
    g_stop = false;

    jclass cls = env->GetObjectClass(cb);
    jmethodID mid = env->GetMethodID(cls, "onText", "([B)V");

    jsize plen = env->GetArrayLength(promptBytes);
    std::string prompt((size_t) plen, '\0');
    env->GetByteArrayRegion(promptBytes, 0, plen, (jbyte *) &prompt[0]);

    const llama_vocab *vocab = llama_model_get_vocab(g_model);
    std::vector<llama_token> tokens(prompt.size() + 16);
    int n = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(),
                           tokens.data(), (int32_t) tokens.size(), false, true);
    if (n < 0) return -2;
    tokens.resize(n);
    if (n > N_CTX - maxTokens) return -3;  // conversa longa demais

    // Reaproveita o começo do texto que ela já leu: só processa a parte nova.
    llama_memory_t mem = llama_get_memory(g_ctx);
    int keep = 0;
    while (keep < n && keep < (int) g_cached.size() && g_cached[keep] == tokens[keep]) keep++;
    if (keep >= n) keep = n - 1;
    if (!llama_memory_seq_rm(mem, 0, keep, -1)) { llama_memory_clear(mem, true); keep = 0; }
    g_cached.assign(tokens.begin(), tokens.begin() + keep);

    for (int i = keep; i < n; i += 512) {
        int len = std::min(512, n - i);
        if (llama_decode(g_ctx, llama_batch_get_one(tokens.data() + i, len)) != 0) {
            llama_memory_clear(mem, true); g_cached.clear(); return -4;
        }
        g_cached.insert(g_cached.end(), tokens.begin() + i, tokens.begin() + i + len);
    }

    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(64, 1.15f, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string pending;
    int produced = 0;
    char buf[256];
    while (produced < maxTokens && !g_stop) {
        llama_token id = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) break;
        int len = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, false);
        if (len > 0) pending.append(buf, (size_t) len);
        size_t ok = utf8_prefix(pending);
        if (ok > 0) { emit(env, cb, mid, pending.substr(0, ok)); pending.erase(0, ok); }
        produced++;
        if (llama_decode(g_ctx, llama_batch_get_one(&id, 1)) != 0) break;
        g_cached.push_back(id);
    }
    llama_sampler_free(smpl);
    return produced;
}
