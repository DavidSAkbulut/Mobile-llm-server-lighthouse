// Speculative decoding: a small draft model of the same family guesses a few tokens, the main
// model checks them all in one pass and keeps the ones it would have picked itself. The main
// model still samples every token, so the answer is the same as without a draft; it just
// arrives faster when the guesses are right.
#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <vector>

#include "llama.h"

// True when the draft's tokens mean the same as the main model's, so its guesses can be checked.
bool lh_vocab_compatible(const llama_model* main_model, const llama_model* draft_model);

struct lh_spec_stats {
    int32_t generated = 0; // tokens handed to emit
    int32_t drafted = 0;   // tokens the draft guessed
    int32_t accepted = 0;  // guesses the main model kept
    int32_t rounds = 0;    // passes of the main model
    int64_t draft_us = 0;  // time spent guessing
    int64_t check_us = 0;  // time the main model spent checking
    int32_t draft_off_at = -1; // answer tokens before drafting was switched off as too slow, or -1
};

struct lh_spec_params {
    int32_t max_guesses = 4;     // guesses per round (best of 4, 6, 8 for 1.5B and 3B main models)
    float min_guess_prob = 0.6f; // stop guessing once the draft is less sure than this
    // Plain rounds that time a token without the draft, then draft rounds before drafting is
    // switched off for the rest of the answer if it costs more per token (lh_draft_gate).
    // probe_rounds = 0 turns the switch off.
    int32_t probe_rounds = 4;
    int32_t judge_after = 6;
};

// Generates up to max_new tokens after a prompt that is already in both contexts.
// main_tokens / draft_tokens must list exactly what each context's KV cache holds; they are kept
// in step. emit gets each answer token (never end-of-generation) and returns false to stop.
// Returns false when a decode failed (not when cancelled).
bool lh_generate_speculative(
        llama_context* main_ctx, std::vector<llama_token>& main_tokens,
        llama_context* draft_ctx, std::vector<llama_token>& draft_tokens,
        llama_sampler* sampler, const llama_vocab* vocab,
        int32_t max_new, int32_t n_ctx, int32_t n_batch, const lh_spec_params& params,
        const std::atomic<bool>& cancelled,
        const std::function<bool(llama_token)>& emit,
        lh_spec_stats& stats);
