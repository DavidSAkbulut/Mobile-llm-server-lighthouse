// Decides during one answer whether the draft model is paying off, from measured time alone.
// A few plain rounds first measure what one token costs without a draft; after enough rounds with
// the draft, drafting stops for the rest of the answer if it costs more per token than that.
// Whether a draft helps depends on the text: it won on short questions and lost 34-42% on a long
// summary (docs/paper), so a fixed on/off setting is wrong for one of them.
#pragma once

#include <cstdint>

class lh_draft_gate {
public:
    // probe_rounds: plain rounds that measure the cost of a token without the draft.
    // judge_after: rounds with the draft before it can be switched off.
    explicit lh_draft_gate(int32_t probe_rounds = 4, int32_t judge_after = 6);

    // Whether the next round should ask the draft for guesses.
    bool want_draft() const;

    // One finished round: whether the draft was asked, the answer tokens it yielded, its time.
    void record(bool drafted, int32_t tokens, int64_t us);

    bool switched_off() const { return off_; }
    // Answer tokens produced before drafting was switched off, or -1 while it is on.
    int32_t switched_off_at() const { return off_at_; }

private:
    int32_t probe_rounds_, judge_after_;
    int32_t plain_rounds_ = 0, draft_rounds_ = 0;
    int64_t plain_us_ = 0, draft_us_ = 0;
    int64_t plain_tokens_ = 0, draft_tokens_ = 0, all_tokens_ = 0;
    bool off_ = false;
    int32_t off_at_ = -1;
};
