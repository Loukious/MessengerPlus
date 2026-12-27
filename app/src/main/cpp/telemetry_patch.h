// Finds the code in libstartup.so that records and uploads usage events without
// going through Java. No Android dependencies, so it can be run against a
// pulled copy of the library on a PC.
//
// The uploaders return nothing, so their first instruction can be replaced with
// `ret`. The recorders first ask whether XAnalytics is set up; replacing that
// call with "no" takes a way out that Messenger has itself.
#pragma once
#include "receipt_patch.h"

namespace telemetry {

constexpr uint32_t ret = 0xd65f03c0;
constexpr uint32_t no = 0x2a1f03e0;  // mov w0, wzr
constexpr int mostRecorders = 16, fewestRecorders = 4, uploaderCount = 3;

// Offsets from the library's base.
struct Range { size_t start, end; };

struct Sites {
    size_t recorders[mostRecorders];  // the calls that ask
    size_t uploaders[uploaderCount];
    int recorderMatches = 0, uploaderMatches = 0;
};

// A whole C string in the constants, or 0 when it isn't there exactly once.
inline size_t findText(const uint8_t* base, size_t start, size_t size, const char* text) {
    const size_t length = strlen(text) + 1;
    size_t found = 0;
    for (size_t at = start; at + length <= size; ++at) {
        const void* const next = memchr(base + at, text[0], size - length - at + 1);
        if (!next) break;
        at = (size_t) (static_cast<const uint8_t*>(next) - base);
        if (base[at - 1] != 0 || memcmp(base + at, text, length) != 0) continue;
        if (found) return 0;
        found = at;
    }
    return found;
}

// Where a function makes room on the stack: `stp x29, x30, [sp, #-??]!`, or
// `sub sp, sp, #??` after code that doesn't continue.
inline bool isStart(const uint8_t* base, size_t at) {
    const uint32_t w = receipts::word(base, at), before = receipts::word(base, at - 4);
    if ((w & 0xffe07fff) == 0xa9a07bfd) return true;
    return (w & 0xffc003ff) == 0xd10003ff && (before == ret || (before >> 26) == 5 || (before & 0xffe0001f) == 0xd4200000);
}

// The uploaders of XAnalytics (two, for the same address) and of Falco. Each
// one names something that no other function mentions.
inline void findUploaders(const uint8_t* base, size_t start, size_t size, Sites* sites) {
    const size_t address = findText(base, start, size, "logging_client_events");
    const size_t host = findText(base, start, size, "IDFA upload host is empty, using the default domain");
    int addresses = 0, hosts = 0;
    for (size_t use = start; use + 8 <= size; use += 4) {
        size_t text;
        if ((receipts::word(base, use) & 0x9f000000) != 0x90000000 || !receipts::adrpAdd(base, use, size, &text) || !text) continue;
        if (text != address && text != host) continue;
        size_t at = use;
        while (at > start && use - at < 0x1000 && !isStart(base, at)) at -= 4;
        if (!isStart(base, at)) continue;
        int& count = text == address ? addresses : hosts;
        const int slot = text == address ? count : 2;
        if (++count > (text == address ? 2 : 1)) return;
        sites->uploaders[slot] = at;
    }
    if (addresses == 2 && hosts == 1 && sites->uploaders[0] != sites->uploaders[1]) sites->uploaderMatches = uploaderCount;
}

inline uint64_t pointer(const uint8_t* base, size_t at) {
    uint64_t value;
    memcpy(&value, base + at, 8);
    return value;
}

// The first call of the function at `at`, when its answer in w0 decides at once
// whether to go on, or 0. `asked` is the function called.
inline size_t setupCheck(const uint8_t* base, size_t at, size_t size, size_t* asked) {
    for (size_t call = at; call < at + 0x60 && call + 8 <= size; call += 4) {
        const uint32_t w = receipts::word(base, call);
        if (!receipts::isBl(w)) continue;
        if ((receipts::word(base, call + 4) & 0xfff8001f) != 0x37000000) return 0;  // tbnz w0, #0, ??
        *asked = call + receipts::signExtend(w & 0x3ffffff, 26) * 4;
        return call;
    }
    return 0;
}

// XAnalytics records through the virtual functions of one class, which is found
// by its name. Its table holds 32-bit distances from the table itself; the one
// before it leads to a pointer to the class's type. `relocation` is what the
// linker added to pointers: the library's address, or 0 for a file.
inline void findRecorders(const uint8_t* base, size_t start, size_t size, const Range* data, int ranges, uint64_t relocation, Sites* sites) {
    const size_t name = findText(base, start, size, "N8facebook10xanalytics14XAnalyticsImplE");
    if (!name) return;
    size_t type = 0, link = 0, table = 0;
    for (int r = 0; r < ranges; ++r) {
        for (size_t at = data[r].start; at + 8 <= data[r].end; at += 8) if (pointer(base, at) == relocation + name) type = at - 8;
    }
    if (!type) return;
    for (int r = 0; r < ranges; ++r) {
        for (size_t at = data[r].start; at + 8 <= data[r].end; at += 8) if (pointer(base, at) == relocation + type) link = at;
    }
    if (!link) return;
    for (int r = 0; r < ranges; ++r) {
        for (size_t at = data[r].start; at + 4 <= data[r].end; at += 4) {
            if ((int64_t) (at + 4) + (int32_t) receipts::word(base, at) != (int64_t) link) continue;
            const size_t candidate = at + 4;
            // Whatever its place in the table, a function that starts with the check records or sends.
            size_t found[mostRecorders], check = 0;
            int count = 0;
            bool same = true;
            for (int i = 0; i < mostRecorders && candidate + i * 4 + 4 <= data[r].end; ++i) {
                const int64_t target = (int64_t) candidate + (int32_t) receipts::word(base, candidate + i * 4);
                if (target < (int64_t) start || target + 0x70 >= (int64_t) size || target % 4) continue;
                size_t asked = 0;
                const size_t call = setupCheck(base, (size_t) target, size, &asked);
                if (!call) continue;
                same = same && (!check || asked == check);
                check = asked;
                found[count++] = call;
            }
            if (!same || count < fewestRecorders) continue;
            if (table) { sites->recorderMatches = 0; return; }
            table = candidate;
            memcpy(sites->recorders, found, count * sizeof *found);
            sites->recorderMatches = count;
        }
    }
}

}  // namespace telemetry
