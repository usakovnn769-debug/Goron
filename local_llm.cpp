#include <jni.h>

#include "llama.h"

#include <algorithm>
#include <cstdint>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

namespace {

std::mutex g_model_mutex;
std::once_flag g_backend_init;
llama_model *g_model = nullptr;

std::string from_java(JNIEnv *env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        throw std::runtime_error("Не удалось прочитать текст запроса.");
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

void throw_java(JNIEnv *env, const char *message) {
    jclass exception = env->FindClass("java/lang/IllegalStateException");
    if (exception != nullptr) {
        env->ThrowNew(exception, message);
    }
}

std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text) {
    const int32_t required = llama_tokenize(
            vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, true, true);
    if (required == INT32_MIN) {
        throw std::runtime_error("Запрос превышает лимит локальной модели.");
    }
    std::vector<llama_token> tokens(static_cast<size_t>(-required));
    const int32_t count = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()),
                                         tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    if (count < 0) {
        throw std::runtime_error("Не удалось разобрать запрос локальной моделью.");
    }
    tokens.resize(static_cast<size_t>(count));
    return tokens;
}

} // namespace

extern "C"
JNIEXPORT jboolean JNICALL
Java_ru_doronkino_garden_LocalModelBridge_nativeLoadModel(JNIEnv *env, jclass, jstring path) {
    try {
        const std::string model_path = from_java(env, path);
        std::lock_guard<std::mutex> lock(g_model_mutex);
        if (g_model != nullptr) {
            llama_model_free(g_model);
            g_model = nullptr;
        }
        std::call_once(g_backend_init, llama_backend_init);
        llama_model_params params = llama_model_default_params();
        params.n_gpu_layers = 0;
        g_model = llama_model_load_from_file(model_path.c_str(), params);
        if (g_model == nullptr) {
            throw std::runtime_error("Модель не открылась. Убедитесь, что файл скачан полностью.");
        }
        return JNI_TRUE;
    } catch (const std::exception &error) {
        throw_java(env, error.what());
        return JNI_FALSE;
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_ru_doronkino_garden_LocalModelBridge_nativeGenerate(JNIEnv *env, jclass, jstring prompt_value,
                                                          jint max_tokens) {
    try {
        const std::string prompt = from_java(env, prompt_value);
        std::lock_guard<std::mutex> lock(g_model_mutex);
        if (g_model == nullptr) {
            throw std::runtime_error("Локальная модель ещё не загружена.");
        }

        constexpr uint32_t context_size = 4096;
        llama_context_params context_params = llama_context_default_params();
        context_params.n_ctx = context_size;
        context_params.n_batch = context_size;
        context_params.n_ubatch = 512;
        const int threads = std::max(2, std::min(4, static_cast<int>(std::thread::hardware_concurrency())));
        context_params.n_threads = threads;
        context_params.n_threads_batch = threads;
        std::unique_ptr<llama_context, decltype(&llama_free)> context(
                llama_init_from_model(g_model, context_params), llama_free);
        if (!context) {
            throw std::runtime_error("Недостаточно свободной памяти для запуска модели. Закройте другие приложения и повторите.");
        }

        const llama_vocab *vocab = llama_model_get_vocab(g_model);
        const std::string formatted =
                "<|im_start|>system\n"
                "Ты — агрономический помощник семьи в Доронкино, Вологодская область. "
                "Отвечай по-русски кратко, не более 5 предложений. Используй сведения об участке из запроса, "
                "не выдумывай факты, погоду, болезни, анализы почвы и дозировки. Отделяй "
                "известное от предположений. Если данных не хватает, уточни это. Если пользователь "
                "просит изменить данные, сначала дай ответ, затем отдельный JSON в блоке ```json "
                "с действием set_harvest_kg, set_bed_area, set_rotation_notes, add_work или "
                "add_problem. Не изменяй данные молча: приложение запросит подтверждение.\n"
                "<|im_end|>\n<|im_start|>user\n" + prompt +
                "\n<|im_end|>\n<|im_start|>assistant\n";
        const std::vector<llama_token> tokens = tokenize(vocab, formatted);
        const uint32_t requested_output = static_cast<uint32_t>(std::max(64, std::min(160, max_tokens)));
        if (tokens.empty() || tokens.size() + 8 >= context_size) {
            throw std::runtime_error("Слишком много данных для одного вопроса. Сократите запрос.");
        }
        const uint32_t output_limit = std::min(
                requested_output, context_size - static_cast<uint32_t>(tokens.size()) - 8);
        if (output_limit < 64) {
            throw std::runtime_error("Данных участка слишком много для контекста модели. Сузьте вопрос.");
        }

        llama_batch batch = llama_batch_get_one(
                const_cast<llama_token *>(tokens.data()), static_cast<int32_t>(tokens.size()));
        if (llama_decode(context.get(), batch) != 0) {
            throw std::runtime_error("Не удалось обработать контекст. Попробуйте сократить вопрос.");
        }

        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
                llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
        if (!sampler) {
            throw std::runtime_error("Не удалось подготовить локальную модель.");
        }
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(40));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.35f));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(42));

        std::string answer;
        answer.reserve(2048);
        for (uint32_t i = 0; i < output_limit; ++i) {
            const llama_token token = llama_sampler_sample(sampler.get(), context.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) {
                break;
            }
            llama_sampler_accept(sampler.get(), token);

            std::vector<char> piece(256);
            int32_t piece_size = llama_token_to_piece(vocab, token, piece.data(),
                                                       static_cast<int32_t>(piece.size()), 0, false);
            if (piece_size < 0) {
                piece.resize(static_cast<size_t>(-piece_size));
                piece_size = llama_token_to_piece(vocab, token, piece.data(),
                                                   static_cast<int32_t>(piece.size()), 0, false);
            }
            if (piece_size > 0) {
                answer.append(piece.data(), static_cast<size_t>(piece_size));
            }

            batch = llama_batch_get_one(const_cast<llama_token *>(&token), 1);
            if (llama_decode(context.get(), batch) != 0) {
                break;
            }
        }

        return env->NewStringUTF(answer.c_str());
    } catch (const std::exception &error) {
        throw_java(env, error.what());
        return nullptr;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_ru_doronkino_garden_LocalModelBridge_nativeUnloadModel(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_model_mutex);
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}
