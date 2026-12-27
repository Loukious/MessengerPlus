// Finds where Messenger applies an incoming "unsend" of an encrypted chat
// (event type 4 in TamTransportUnifiedBatchInsert, libstartup.so). No Android
// dependencies, so it can be run against a pulled copy of the library on a PC.
#pragma once
#include "pattern.h"
#include "receipt_patch.h"

namespace unsend {

struct Site {
    size_t remove = 0;     // offset of the code that deletes the original message
    size_t finish = 0;     // offset of the code after a successful unsend
    uint32_t replaced = 0; // the first instruction at `remove`
    // Where the function keeps things; these change between versions.
    int32_t message = 0;   // [x29, #..]: the original's pk
    int32_t result = 0;    // [x29, #..]: the pk of the resulting message
    int32_t status = 0;    // [x29, #..]: the last database result
    uint32_t sender = 0;   // [sp, #..]: "missing" flag, with the original's sender 8 bytes further
};

// The original message was looked up at this point, and nothing has been
// changed yet. The code makes three calls; what it does between them has to
// match, in any order, with any offsets and registers that agree.
inline bool isRemove(const uint8_t* base, size_t at, Site* site) {
    using namespace pattern;
    uint32_t w[22];
    memcpy(w, base + at, sizeof w);
    if (!matches(w[5], call) || !matches(w[7], call) || !matches(w[16], call)) return false;
    static constexpr Code first[5] = {
        {0xf94003e0, 0xffc003e0},  // ldr thread, [sp, #??]
        loadFrame(1), moveAny(0), exactly(0xaa1f03e2), moveAny(3),
    };
    static constexpr Code second[8] = {
        loadFrame(1), frameAddress(5), frameAddress(6), moveAny(0), moveAny(2), exactly(0x52800023), exactly(0xaa1f03e4), clearFrame,
    };
    uint32_t a[5], b[8];
    if (!anyOrder(w, first, a) || !matches(w[6], loadFrame(0)) || !anyOrder(w + 8, second, b) || !matches(w[17], storeResult) ||
        !matches(w[18], ifNotZero) || !matches(w[19], {0x394003e0, 0xffc003e0}) || !matches(w[20], {0x384003a0, 0xffe00fe0}) ||
        !matches(w[21], jump)) return false;
    const uint32_t thread = a[0] & 31, database = source(a[2]);
    if (source(a[4]) != thread || source(b[4]) != thread || source(b[3]) != database || thread == database) return false;
    const int32_t message = frameOffset(a[1]), old = frameOffset(w[6]);
    if (frameOffset(b[0]) != message || frameOffset(b[7]) != old || (int32_t) immediate(b[2]) != -old) return false;
    site->remove = at;
    site->replaced = w[0];
    site->message = message;
    site->status = frameOffset(w[17]);
    site->sender = immediate(w[19]);
    return true;
}

// `text` is loaded into x1 at `at`.
inline bool loads(const uint8_t* base, size_t at, size_t size, const char* text) {
    size_t found;
    const size_t length = strlen(text) + 1;
    return (receipts::word(base, at) & 0x9f00001f) == 0x90000001 && receipts::adrpAdd(base, at, size, &found) &&
        found + length <= size && !memcmp(base + found, text, length);
}

// RELEASE of the savepoint, then the common exit with result 0 (success).
inline bool isFinish(const uint8_t* base, size_t at, size_t size, int32_t* status) {
    using namespace pattern;
    if (at + 28 > size || !loads(base, at, size, "RELEASE TamInternalMessageUnsend")) return false;
    uint32_t w[7];
    memcpy(w, base + at, sizeof w);
    if (!matches(w[2], call) || !matches(w[3], storeResult) || !matches(w[4], ifNotZero) ||
        !matches(w[5], {0x2a1f03e0, 0xffffffe0}) || !matches(w[6], jump)) return false;  // mov w??, wzr
    *status = frameOffset(w[3]);
    return true;
}

// The resulting pk is cleared where the savepoint is made and read back after it.
inline bool findResult(const uint8_t* base, size_t at, size_t size, int32_t* result) {
    using namespace pattern;
    int cleared = 0;
    for (size_t i = at; i < at + 24 && i + 4 <= size; i += 4) {
        const uint32_t w = receipts::word(base, i);
        if (matches(w, clearFrame)) { *result = frameOffset(w); ++cleared; }
    }
    if (cleared != 1) return false;
    for (size_t i = at + 24; i < at + 0x90 && i + 4 <= size; i += 4) {
        const uint32_t w = receipts::word(base, i);
        if ((w & 0xffe00fe0) == 0xf84003a0 && frameOffset(w) == *result) return true;  // ldur x??, [x29, #result]
    }
    return false;
}

// The code before `remove` reads the time and sender of the original from the
// database: its last argument is where the sender goes.
inline bool readsSender(const uint8_t* base, size_t start, size_t size, const Site& site) {
    const size_t low = site.remove > start + 0x8000 ? site.remove - 0x8000 : start;
    const size_t high = site.remove + 0x8000 < size ? site.remove + 0x8000 : size;
    int found = 0;
    for (size_t at = low; at + 4 <= high; at += 4) {
        const uint32_t w = receipts::word(base, at);
        int64_t target = 0;
        if (pattern::matches(w, pattern::jump)) target = (int64_t) at + receipts::signExtend(w & 0x3ffffff, 26) * 4;
        else if ((w & 0xff000010) == 0x54000000) target = (int64_t) at + receipts::signExtend((w >> 5) & 0x7ffff, 19) * 4;  // b.??
        else continue;
        if (target != (int64_t) site.remove) continue;
        ++found;
        bool same = false;
        for (size_t back = at; back > start && at - back < 0x40; back -= 4) {
            const uint32_t before = receipts::word(base, back);
            if (!pattern::matches(before, pattern::stackAddress(6))) continue;
            same = pattern::immediate(before) == site.sender;
            break;
        }
        if (!same) return false;
    }
    return found > 0;
}

// Returns the number of matches; `site` is only valid when that is exactly 1.
// Everything read from the code is confirmed in a second place.
inline int find(const uint8_t* base, size_t start, size_t size, Site* site) {
    int removes = 0, finishes = 0, results = 0;
    size_t finish = 0;
    int32_t status = 0, result = 0;
    for (size_t at = start; at + 88 <= size; at += 4) {
        const uint32_t w = receipts::word(base, at);
        if (pattern::matches(receipts::word(base, at + 20), pattern::call) && isRemove(base, at, site)) ++removes;
        if ((w & 0x9f00001f) != 0x90000001) continue;
        if (isFinish(base, at, size, &status)) { finish = at; ++finishes; }
        else if (loads(base, at, size, "SAVEPOINT TamInternalMessageUnsend") && findResult(base, at, size, &result)) ++results;
    }
    if (!removes || !finishes || !results) return 0;
    if (removes > 1 || finishes > 1 || results > 1) return 2;
    site->finish = finish;
    site->result = result;
    // Both belong to the same function, which uses one stack frame.
    const size_t distance = site->remove > finish ? site->remove - finish : finish - site->remove;
    if (distance >= 0x8000 || site->status != status || site->sender % 8 || site->sender + 8 >= 4096 * 8) return 0;
    return readsSender(base, start, size, *site) ? 1 : 0;
}

// What the code below shares with the rest of the module.
struct State {
    uint64_t ownId;     // the account; 0 while unknown
    uint64_t kept;      // number of messages kept so far
    uint64_t pks[64];   // the latest ones: number n is at n % 64
};

// Goes to `finish` instead of deleting, unless the message is the account's own.
// Messenger's code after a successful unsend expects the pk of the resulting
// message in `result`. Only one thread writes to Messenger's database.
inline size_t writeTrampoline(uint32_t* out, const Site& site, uint64_t base, uint64_t state) {
    const auto frame = [](int32_t offset) { return ((uint32_t) offset & 0x1ff) << 12; };
    const uint32_t code[24] = {
        0x5800030c,  //  0 ldr x12, 24           state
        0xf940018e,  //  1 ldr x14, [x12]        own id
        0xb400024e,  //  2 cbz x14, 20
        0xf94003ed | (site.sender / 8 + 1) << 10,  //  3 ldr x13, [sp, #sender + 8]
        0xb400020d,  //  4 cbz x13, 20
        0xeb0e01bf,  //  5 cmp x13, x14
        0x540001c0,  //  6 b.eq 20
        0x394003ef | site.sender << 10,  //  7 ldrb w15, [sp, #sender]
        0x3500018f,  //  8 cbnz w15, 20
        0xf84003a8 | frame(site.message),  //  9 ldur x8, [x29, #message]
        0xf940058d,  // 10 ldr x13, [x12, #8]
        0x924015af,  // 11 and x15, x13, #63
        0x8b0f0d8f,  // 12 add x15, x12, x15, lsl #3
        0xf90009e8,  // 13 str x8, [x15, #16]
        0x910005ad,  // 14 add x13, x13, #1
        0x9100218f,  // 15 add x15, x12, #8
        0xc89ffded,  // 16 stlr x13, [x15]
        0xf80003a8 | frame(site.result),  // 17 stur x8, [x29, #result]
        0x58000110,  // 18 ldr x16, 26           finish
        0xd61f0200,  // 19 br x16
        site.replaced,  // 20 the replaced instruction
        0x580000f0,  // 21 ldr x16, 28           the one after it
        0xd61f0200,  // 22 br x16
        0xd503201f,
    };
    const uint64_t literals[3] = {state, base + site.finish, base + site.remove + 4};
    memcpy(out, code, sizeof code);
    memcpy(out + 24, literals, sizeof literals);
    return sizeof code + sizeof literals;
}

}  // namespace unsend
