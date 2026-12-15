#include "speculative.h"

#include "draft_gate.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstring>

// Upper limit for lh_spec_params::max_guesses (the batch is sized for it).
static constexpr int32_t MAX_GUESSES = 16;
// The first few ids are control tokens that may differ between sizes of one family.
static constexpr int32_t VOCAB_CHECK_FROM = 5;
static constexpr int32_t VOCAB_MAX_SIZE_DIFF = 128;

bool lh_vocab_compatible(const llama_model* main_model, const llama_model* draft_model) {
    // Recurrent caches cannot drop rejected guesses.
    for (const llama_model* m : {main_model, draft_model}) {
        if (llama_model_is_recurrent(m) || llama_model_is_hybrid(m)) return false;
    }
    const llama_vocab* a = llama_model_get_vocab(main_model);
    const llama_vocab* b = llama_model_get_vocab(draft_model);
    if (llama_vocab_type(a) != llama_vocab_type(b)) return false;
    if (llama_vocab_get_add_bos(a) != llama_vocab_get_add_bos(b)) return false;
    if (llama_vocab_get_add_bos(a) && llama_vocab_bos(a) != llama_vocab_bos(b)) return false;
    if (llama_vocab_eos(a) != llama_vocab_eos(b)) return false;
    const int32_t na = llama_vocab_n_tokens(a), nb = llama_vocab_n_tokens(b);
    if (std::abs(na - nb) > VOCAB_MAX_SIZE_DIFF) return false;
    for (int32_t i = VOCAB_CHECK_FROM; i < std::min(na, nb); ++i) {
        if (std::strcmp(llama_vocab_get_text(a, i), llama_vocab_get_text(b, i)) != 0) return false;
    }
    return true;
}

static size_t shared_prefix(const std::vector<llama_token>& a, const std::vector<llama_token>& b) {
    size_t n = std::min(a.size(), b.size()), i = 0;
    while (i < n && a[i] == b[i]) ++i;
    return i;
}

// Drops the cache entries from position keep on.
static bool trim(llama_context* ctx, std::vector<llama_token>& tokens, size_t keep) {
    if (tokens.size() <= keep) return true;
    if (!llama_memory_seq_rm(llama_get_memory(ctx), -1, (llama_pos)keep, -1)) return false;
    tokens.resize(keep);
    return true;
}

static void reset(llama_context* ctx, std::vector<llama_token>& tokens) {
    llama_memory_clear(llama_get_memory(ctx), true);
    tokens.clear();
}

// Reads add into ctx in slices of n_batch; the last token's logits are then ready.
static bool decode_all(llama_context* ctx, std::vector<llama_token>& tokens, std::vector<llama_token> add,
                       int32_t n_batch, const std::atomic<bool>& cancelled) {
    for (size_t i = 0; i < add.size(); i += (size_t)n_batch) {
        if (cancelled.load()) return false;
        int32_t n = (int32_t)std::min(add.size() - i, (size_t)n_batch);
        if (llama_decode(ctx, llama_batch_get_one(add.data() + i, n)) != 0) return false;
        tokens.insert(tokens.end(), add.begin() + (std::ptrdiff_t)i, add.begin() + (std::ptrdiff_t)i + n);
    }
    return true;
}

// The draft's most likely next token and how sure it is.
static llama_token top_choice(llama_context* ctx, int32_t n_vocab, float& prob) {
    const float* logits = llama_get_logits_ith(ctx, -1);
    int32_t best = 0;
    for (int32_t i = 1; i < n_vocab; ++i) {
        if (logits[i] > logits[best]) best = i;
    }
    double sum = 0.0;
    for (int32_t i = 0; i < n_vocab; ++i) sum += std::exp((double)(logits[i] - logits[best]));
    prob = (float)(1.0 / sum);
    return best;
}

// Lets the draft guess up to max tokens after last, which it reads first.
static void guess(llama_context* draft_ctx, std::vector<llama_token>& draft_tokens,
                  const std::vector<llama_token>& main_tokens, llama_token last,
                  int32_t max, float min_prob, int32_t n_main_vocab, int32_t n_batch,
                  const std::atomic<bool>& cancelled, std::vector<llama_token>& out) {
    // Bring the draft up to what the main model has read: after a round only the guesses the
    // main model rejected differ.
    size_t keep = shared_prefix(draft_tokens, main_tokens);
    if (!trim(draft_ctx, draft_tokens, keep)) {
        reset(draft_ctx, draft_tokens);
        keep = 0;
    }
    std::vector<llama_token> add(main_tokens.begin() + (std::ptrdiff_t)keep, main_tokens.end());
    add.push_back(last);
    if (!decode_all(draft_ctx, draft_tokens, std::move(add), n_batch, cancelled)) {
        reset(draft_ctx, draft_tokens);
        return;
    }
    const int32_t n_vocab = llama_vocab_n_tokens(llama_model_get_vocab(llama_get_model(draft_ctx)));
    while ((int32_t)out.size() < max && !cancelled.load()) {
        float prob = 0.0f;
        llama_token t = top_choice(draft_ctx, n_vocab, prob);
        if (prob < min_prob || t >= n_main_vocab) break;
        out.push_back(t);
        if ((int32_t)out.size() == max) break;
        if (llama_decode(draft_ctx, llama_batch_get_one(&t, 1)) != 0) break;
        draft_tokens.push_back(t);
    }
}

bool lh_generate_speculative(
        llama_context* main_ctx, std::vector<llama_token>& main_tokens,
        llama_context* draft_ctx, std::vector<llama_token>& draft_tokens,
        llama_sampler* sampler, const llama_vocab* vocab,
        int32_t max_new, int32_t n_ctx, int32_t n_batch, const lh_spec_params& params,
        const std::atomic<bool>& cancelled,
        const std::function<bool(llama_token)>& emit,
        lh_spec_stats& stats) {
    const int32_t n_main_vocab = llama_vocab_n_tokens(vocab);
    llama_batch batch = llama_batch_init(MAX_GUESSES + 1, 0, 1);
    std::vector<llama_token> guesses;
    bool ok = true;
    const int32_t guess_limit = std::clamp(params.max_guesses, 0, MAX_GUESSES);
    using clock = std::chrono::steady_clock;
    auto us = [](clock::time_point a, clock::time_point b) {
        return (int64_t)std::chrono::duration_cast<std::chrono::microseconds>(b - a).count();
    };

    // Without a probe there is no plain cost to compare with, and the gate never switches off.
    lh_draft_gate gate(params.probe_rounds, params.judge_after);
    llama_token next = llama_sampler_sample(sampler, main_ctx, -1);
    while (!cancelled.load()) {
        if (llama_vocab_is_eog(vocab, next) || !emit(next) || ++stats.generated >= max_new) break;
        const int32_t room = n_ctx - (int32_t)main_tokens.size() - 1;
        if (room <= 0) break;

        guesses.clear();
        const int32_t max_guesses = gate.want_draft()
                ? std::min({guess_limit, max_new - stats.generated, room - 1}) : 0;
        const auto t0 = clock::now();
        if (max_guesses > 0) {
            guess(draft_ctx, draft_tokens, main_tokens, next, max_guesses, params.min_guess_prob,
                  n_main_vocab, n_batch, cancelled, guesses);
        }
        const auto t1 = clock::now();

        // The main model reads next and every guess in one pass, with logits for each.
        const size_t base = main_tokens.size();
        batch.n_tokens = 0;
        for (size_t i = 0; i <= guesses.size(); ++i) {
            batch.token[i] = i == 0 ? next : guesses[i - 1];
            batch.pos[i] = (llama_pos)(base + i);
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = 1;
            ++batch.n_tokens;
        }
        if (llama_decode(main_ctx, batch) != 0) {
            ok = cancelled.load();
            break;
        }
        stats.draft_us += us(t0, t1);
        stats.check_us += us(t1, clock::now());
        ++stats.rounds;
        main_tokens.push_back(next);
        main_tokens.insert(main_tokens.end(), guesses.begin(), guesses.end());
        stats.drafted += (int32_t)guesses.size();

        // Keep guesses while the main model samples the same token; its first own pick after
        // them is the next token.
        int32_t kept = 0;
        bool stop = false;
        for (int32_t i = 0; i <= (int32_t)guesses.size(); ++i) {
            llama_token t = llama_sampler_sample(sampler, main_ctx, i);
            if (i < (int32_t)guesses.size() && t == guesses[i]) {
                ++kept;
                if (llama_vocab_is_eog(vocab, t) || !emit(t) || ++stats.generated >= max_new) {
                    stop = true;
                    break;
                }
                continue;
            }
            next = t;
            break;
        }
        stats.accepted += kept;
        gate.record(max_guesses > 0, kept + 1, us(t0, clock::now()));
        if (gate.switched_off() && stats.draft_off_at < 0) stats.draft_off_at = gate.switched_off_at();
        if (!trim(main_ctx, main_tokens, base + 1 + (size_t)kept)) {
            // Cannot happen for the caches lh_vocab_compatible allows; never leave it inconsistent.
            reset(main_ctx, main_tokens);
            break;
        }
        if (stop) break;
    }
    llama_batch_free(batch);
    return ok;
}
