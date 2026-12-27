// Matches ARM64 instructions with wildcards. An update that only recompiles
// Messenger moves things around: stack offsets, jump distances, registers and
// the order of neighbouring instructions change, what they do doesn't.
// Offsets aren't whole bytes, so a mask marks the bits that have to match.
#pragma once
#include <cstddef>
#include <cstdint>

namespace pattern {

struct Code { uint32_t value, mask; };

inline bool matches(uint32_t word, Code code) { return (word & code.mask) == code.value; }

constexpr Code exactly(uint32_t word) { return {word, 0xffffffff}; }
constexpr Code call = {0x94000000, 0xfc000000};
constexpr Code jump = {0x14000000, 0xfc000000};
constexpr Code ifNotZero = {0x35000000, 0xff00001f};                                       // cbnz w0, ??

// With x29 as the base: [x29, #??].
constexpr Code loadFrame(uint32_t r) { return {0xf84003a0 | r, 0xffe00fff}; }              // ldur xr
constexpr Code clearFrame = {0xf80003bf, 0xffe00fff};                                      // stur xzr
constexpr Code storeResult = {0xb80003a0, 0xffe00fff};                                     // stur w0
constexpr Code frameAddress(uint32_t r) { return {0xd10003a0 | r, 0xffc003ff}; }           // sub xr, x29, #??
constexpr Code stackAddress(uint32_t r) { return {0x910003e0 | r, 0xffc003ff}; }           // add xr, sp, #??
constexpr Code moveAny(uint32_t r) { return {0xaa0003e0 | r, 0xffe0ffff}; }                // mov xr, x??

inline int32_t frameOffset(uint32_t word) { return (int32_t) (word << 11) >> 23; }         // of ldur and stur
inline uint32_t immediate(uint32_t word) { return (word >> 10) & 0xfff; }                  // of add, sub, ldr and ldrb
inline uint32_t source(uint32_t word) { return (word >> 16) & 31; }                        // of mov

// Matches `count` instructions in any order. found[i] is the word that matched codes[i].
template <size_t count>
bool anyOrder(const uint32_t* words, const Code (&codes)[count], uint32_t (&found)[count]) {
    uint32_t used = 0;
    for (size_t i = 0; i < count; ++i) {
        size_t w = 0;
        while (w < count && ((used >> w & 1) || !matches(words[w], codes[i]))) ++w;
        if (w == count) return false;
        used |= 1u << w;
        found[i] = words[w];
    }
    return true;
}

}  // namespace pattern
