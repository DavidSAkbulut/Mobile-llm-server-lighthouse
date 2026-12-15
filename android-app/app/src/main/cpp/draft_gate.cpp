#include "draft_gate.h"

lh_draft_gate::lh_draft_gate(int32_t probe_rounds, int32_t judge_after)
    : probe_rounds_(probe_rounds < 0 ? 0 : probe_rounds), judge_after_(judge_after < 1 ? 1 : judge_after) {}

bool lh_draft_gate::want_draft() const {
    return !off_ && plain_rounds_ >= probe_rounds_;
}

void lh_draft_gate::record(bool drafted, int32_t tokens, int64_t us) {
    all_tokens_ += tokens;
    if (!drafted) {
        ++plain_rounds_;
        plain_tokens_ += tokens;
        plain_us_ += us;
        return;
    }
    ++draft_rounds_;
    draft_tokens_ += tokens;
    draft_us_ += us;
    if (off_ || draft_rounds_ < judge_after_ || plain_tokens_ == 0 || draft_tokens_ == 0) return;
    // Cost per token with the draft against without it, compared without division.
    if (draft_us_ * plain_tokens_ >= plain_us_ * draft_tokens_) {
        off_ = true;
        off_at_ = (int32_t)all_tokens_;
    }
}
