// Tests for lh_draft_gate. Built for the phone and run there: tools/native-test.sh
#include "draft_gate.h"

#include <cstdio>

static int failures = 0;
#define CHECK(cond)                                                          \
    do {                                                                     \
        if (!(cond)) {                                                       \
            std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);      \
            ++failures;                                                      \
        }                                                                    \
    } while (0)

// Plain rounds: one token each at plain_us.
static void probe(lh_draft_gate& g, int rounds, int64_t plain_us) {
    for (int i = 0; i < rounds; ++i) {
        CHECK(!g.want_draft());
        g.record(false, 1, plain_us);
    }
}

static void starts_with_plain_rounds_then_drafts() {
    lh_draft_gate g(4, 6);
    probe(g, 4, 150000);
    CHECK(g.want_draft());
    CHECK(!g.switched_off());
    CHECK(g.switched_off_at() == -1);
}

static void keeps_a_draft_that_pays() {
    lh_draft_gate g(4, 6);
    probe(g, 4, 150000);
    // 125 ms a token, cheaper than 150 ms.
    for (int i = 0; i < 20; ++i) {
        CHECK(g.want_draft());
        g.record(true, 36, 4500000); // 36 tokens in 4.5 s
    }
    CHECK(!g.switched_off());
}

static void switches_off_a_draft_that_loses() {
    lh_draft_gate g(4, 6);
    probe(g, 4, 150000);
    // 2 tokens per 456 ms round = 228 ms a token, dearer than 150 ms.
    for (int i = 0; i < 5; ++i) {
        CHECK(g.want_draft());
        g.record(true, 2, 456000);
    }
    CHECK(g.want_draft()); // not judged before six draft rounds
    g.record(true, 2, 456000);
    CHECK(g.switched_off());
    CHECK(!g.want_draft());
    CHECK(g.switched_off_at() == 4 + 6 * 2);
    // Stays off.
    g.record(false, 1, 150000);
    CHECK(!g.want_draft());
    CHECK(g.switched_off_at() == 16);
}

static void switches_off_when_the_draft_turns_bad_later() {
    lh_draft_gate g(4, 6);
    probe(g, 4, 100000);
    for (int i = 0; i < 6; ++i) g.record(true, 4, 300000); // 75 ms a token
    CHECK(g.want_draft());
    for (int i = 0; i < 30 && g.want_draft(); ++i) g.record(true, 1, 300000); // 300 ms a token
    CHECK(g.switched_off());
}

static void rounds_without_guesses_do_not_count_as_draft_rounds() {
    lh_draft_gate g(4, 6);
    probe(g, 4, 150000);
    for (int i = 0; i < 10; ++i) g.record(false, 1, 150000); // e.g. no room left for guesses
    g.record(true, 1, 900000);
    CHECK(!g.switched_off());
}

static void a_draft_exactly_as_fast_as_plain_is_switched_off() {
    lh_draft_gate g(2, 2);
    probe(g, 2, 100000);
    g.record(true, 2, 200000);
    g.record(true, 2, 200000);
    CHECK(g.switched_off());
}

static void no_plain_measurement_never_switches_off() {
    lh_draft_gate g(0, 2);
    CHECK(g.want_draft());
    for (int i = 0; i < 10; ++i) g.record(true, 1, 900000);
    CHECK(!g.switched_off());
}

int main() {
    starts_with_plain_rounds_then_drafts();
    keeps_a_draft_that_pays();
    switches_off_a_draft_that_loses();
    switches_off_when_the_draft_turns_bad_later();
    rounds_without_guesses_do_not_count_as_draft_rounds();
    a_draft_exactly_as_fast_as_plain_is_switched_off();
    no_plain_measurement_never_switches_off();
    std::printf(failures == 0 ? "draft_gate: all tests passed\n" : "draft_gate: %d failed\n", failures);
    return failures == 0 ? 0 : 1;
}
