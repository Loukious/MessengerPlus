// Applies receipt_patch.h, unsend_patch.h, unsend_rules.h, telemetry_patch.h and encoder_patch.h to Messenger's loaded libraries.
#include <jni.h>
#include <link.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cinttypes>
#include <cstdio>
#include <mutex>
#include <type_traits>

#include "encoder_patch.h"
#include "receipt_patch.h"
#include "reuse_patch.h"
#include "telemetry_patch.h"
#include "unsend_patch.h"
#include "unsend_rules.h"

#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif

namespace {

// Keep in sync with NativeReceipts.kt.
enum Result { INSTALLED = 0, NOT_LOADED = 1, NOT_FOUND = 2, AMBIGUOUS = 3, NO_MEMORY = 4, PROTECTED = 5, UNSUPPORTED = 6 };

unsend::State unsendState;

struct Library {
    const char* name = "/libstartup.so";
    const uint8_t* base = nullptr;
    size_t size = 0;
    const ElfW(Dyn)* dynamic = nullptr;
    telemetry::Range data[8];  // the segments that aren't code
    int ranges = 0;
};

int findLibrary(dl_phdr_info* info, size_t, void* out) {
    auto* library = static_cast<Library*>(out);
    const size_t length = info->dlpi_name ? strlen(info->dlpi_name) : 0, wanted = strlen(library->name);
    if (length < wanted || strcmp(info->dlpi_name + length - wanted, library->name) != 0) return 0;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            library->dynamic = reinterpret_cast<const ElfW(Dyn)*>(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
        }
    }
    library->ranges = 0;
    for (int i = 0; i < info->dlpi_phnum && library->ranges < 8; ++i) {
        const auto& segment = info->dlpi_phdr[i];
        if (segment.p_type != PT_LOAD || (segment.p_flags & PF_X) || !(segment.p_flags & PF_R)) continue;
        library->data[library->ranges++] = {segment.p_vaddr, segment.p_vaddr + (segment.p_filesz & ~(size_t) 7)};
    }
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        const auto& segment = info->dlpi_phdr[i];
        // Code and its constants share the first segment.
        if (segment.p_type != PT_LOAD || segment.p_vaddr != 0 || !(segment.p_flags & PF_X) || !(segment.p_flags & PF_R)) continue;
        library->base = reinterpret_cast<const uint8_t*>(info->dlpi_addr);
        library->size = segment.p_filesz & ~(size_t) 3;
        return 1;
    }
    return 0;
}

// An exported function. dlsym can't be used: the module's libraries live in a
// linker namespace that doesn't see Messenger's.
void* exported(const Library& library, const char* name) {
    const ElfW(Sym)* symbols = nullptr;
    const char* strings = nullptr;
    const uint32_t* table = nullptr;
    for (const ElfW(Dyn)* entry = library.dynamic; entry && entry->d_tag != DT_NULL; ++entry) {
        const uint8_t* const at = library.base + entry->d_un.d_ptr;
        if (entry->d_tag == DT_SYMTAB) symbols = reinterpret_cast<const ElfW(Sym)*>(at);
        else if (entry->d_tag == DT_STRTAB) strings = reinterpret_cast<const char*>(at);
        else if (entry->d_tag == DT_GNU_HASH) table = reinterpret_cast<const uint32_t*>(at);
    }
    if (!symbols || !strings || !table) return nullptr;
    uint32_t hash = 5381;
    for (const char* c = name; *c; ++c) hash = hash * 33 + (uint8_t) *c;
    const uint32_t count = table[0], first = table[1], filters = table[2];
    const uint32_t* const buckets = table + 4 + filters * (sizeof(ElfW(Addr)) / 4);
    const uint32_t* const chain = buckets + count;
    uint32_t i = count ? buckets[hash % count] : 0;
    if (i < first) return nullptr;
    for (;; ++i) {
        const uint32_t found = chain[i - first];
        if ((found | 1) == (hash | 1) && !strcmp(strings + symbols[i].st_name, name) && symbols[i].st_shndx) {
            return const_cast<uint8_t*>(library.base) + symbols[i].st_value;
        }
        if (found & 1) return nullptr;
    }
}

// One page that a B instruction at `from` can reach (+-128 MB), taken from the
// gaps between existing mappings.
void* pageNear(uintptr_t from, size_t page) {
    constexpr uintptr_t reach = 126u << 20;
    const uintptr_t low = from > reach ? (from - reach) & ~(page - 1) : page, high = from + reach;
    FILE* const maps = fopen("/proc/self/maps", "re");
    if (!maps) return nullptr;
    void* result = nullptr;
    uintptr_t gapStart = low;
    char line[1024];
    bool lineStart = true, more = true;
    while (!result && more) {
        uintptr_t start = high, end = high;  // past the last mapping
        more = fgets(line, sizeof line, maps) != nullptr;
        if (more) {
            const bool first = lineStart;
            lineStart = strchr(line, '\n') != nullptr;
            if (!first || sscanf(line, "%" SCNxPTR "-%" SCNxPTR, &start, &end) != 2) continue;
        }
        const uintptr_t gapEnd = start < high ? start : high;
        // Another thread may take the gap meanwhile, so try a few pages of it.
        for (int tries = 0; !result && tries < 4 && gapStart + page <= gapEnd; ++tries, gapStart += page) {
            void* const wanted = reinterpret_cast<void*>(gapStart);
            void* const got = mmap(wanted, page, PROT_READ | PROT_WRITE,
                                   MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
            if (got == wanted) result = got;
            else if (got != MAP_FAILED) munmap(got, page);  // older kernels ignore the flag
        }
        if (start >= high) break;
        if (end > gapStart) gapStart = end;
    }
    fclose(maps);
    return result;
}

// Replaces one instruction. The page stays executable throughout: other threads
// may be running it.
bool replaceInstruction(uintptr_t at, uint32_t instruction, size_t page) {
    static std::mutex oneAtATime;  // two patches can be on the same page
    const std::lock_guard<std::mutex> lock(oneAtATime);
    void* const target = reinterpret_cast<void*>(at & ~(page - 1));
    if (mprotect(target, page, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) return false;
    __atomic_store_n(reinterpret_cast<uint32_t*>(at), instruction, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char*>(at), reinterpret_cast<char*>(at + 4));
    mprotect(target, page, PROT_READ | PROT_EXEC);
    return true;
}

#if defined(__aarch64__)
// Sends the code at `patchAt` to a new page, which `write` fills. It returns
// the number of bytes written.
template <typename Write>
int redirect(uintptr_t patchAt, Write write) {
    const size_t page = (size_t) sysconf(_SC_PAGESIZE);
    void* const code = pageNear(patchAt, page);
    if (!code) return NO_MEMORY;
    const size_t bytes = write(static_cast<uint32_t*>(code));
    if (mprotect(code, page, PROT_READ | PROT_EXEC) != 0) {
        munmap(code, page);
        return NO_MEMORY;
    }
    __builtin___clear_cache(static_cast<char*>(code), static_cast<char*>(code) + bytes);
    const int64_t distance = (int64_t) reinterpret_cast<uintptr_t>(code) - (int64_t) patchAt;
    if (!replaceInstruction(patchAt, 0x14000000 | ((uint32_t) (distance / 4) & 0x3ffffff), page)) {
        munmap(code, page);
        return PROTECTED;
    }
    return INSTALLED;
}

// Runs `replacement` in place of the function at `at`; `original` calls the real one.
template <typename Function>
int replaceFunction(uintptr_t at, void* replacement, Function* original) {
    // It has to start by making room on the stack; that works anywhere.
    const uint32_t first = *reinterpret_cast<uint32_t*>(at), kind = first >> 24;
    if (((first >> 5) & 31) != 31 || (kind != 0xa9 && kind != 0x6d && kind != 0xd1)) return NOT_FOUND;
    return redirect(at, [&](uint32_t* code) -> size_t {
        const uint32_t instructions[8] = {
            0x58000110, 0xd61f0200, 0xd503201f, 0xd503201f,         // ldr x16, 8; br x16
            first, 0x580000b0, 0xd61f0200, 0xd503201f,              // ...; ldr x16, 10; br x16
        };
        const uint64_t literals[2] = {reinterpret_cast<uint64_t>(replacement), at + 4};
        memcpy(code, instructions, sizeof instructions);
        memcpy(code + 8, literals, sizeof literals);
        *original = reinterpret_cast<Function>(code + 4);
        return sizeof instructions + sizeof literals;
    });
}
#endif

int installReadSelf() {
#if !defined(__aarch64__)
    return UNSUPPORTED;
#else
    static bool installed = false;
    if (installed) return INSTALLED;
    Library library;
    dl_iterate_phdr(findLibrary, &library);
    if (!library.base) return NOT_LOADED;
    uint32_t alwaysReadSelf = 0;
    const size_t at = receipts::findReadType(library.base, 0x1000, library.size, &alwaysReadSelf);
    if (!at) return NOT_FOUND;
    if (!replaceInstruction(reinterpret_cast<uintptr_t>(library.base) + at, alwaysReadSelf,
                            (size_t) sysconf(_SC_PAGESIZE))) return PROTECTED;
    installed = true;
    return INSTALLED;
#endif
}

int installAudioMode() {
#if !defined(__aarch64__)
    return UNSUPPORTED;
#else
    static bool installed = false;
    if (installed) return INSTALLED;
    Library library;
    library.name = "/liborca.so";
    dl_iterate_phdr(findLibrary, &library);
    if (!library.base) return NOT_LOADED;
    size_t at = 0;
    const int matches = encoder::findVoipMode(library.base, 0x1000, library.size, &at);
    if (matches != 1) return matches ? AMBIGUOUS : NOT_FOUND;
    if (!replaceInstruction(reinterpret_cast<uintptr_t>(library.base) + at, encoder::audioMode,
                            (size_t) sysconf(_SC_PAGESIZE))) return PROTECTED;
    installed = true;
    return INSTALLED;
#endif
}

int installKeepUnsent() {
#if !defined(__aarch64__)
    return UNSUPPORTED;
#else
    static bool installed = false;
    if (installed) return INSTALLED;
    Library library;
    dl_iterate_phdr(findLibrary, &library);
    if (!library.base) return NOT_LOADED;
    unsend::Site site;
    const int matches = unsend::find(library.base, 0x1000, library.size, &site);
    if (matches != 1) return matches ? AMBIGUOUS : NOT_FOUND;
    const auto base = reinterpret_cast<uintptr_t>(library.base);
    const int result = redirect(base + site.remove, [&](uint32_t* code) {
        return unsend::writeTrampoline(code, site, base, reinterpret_cast<uint64_t>(&unsendState));
    });
    installed = result == INSTALLED;
    return result;
#endif
}

int installNoReuse() {
#if !defined(__aarch64__)
    return UNSUPPORTED;
#else
    static bool installed = false;
    if (installed) return INSTALLED;
    Library library;
    dl_iterate_phdr(findLibrary, &library);
    if (!library.base) return NOT_LOADED;
    size_t at = 0;
    const int matches = reuse::findSign(library.base, 0x1000, library.size, &at);
    if (matches != 1) return matches ? AMBIGUOUS : NOT_FOUND;
    if (!replaceInstruction(reinterpret_cast<uintptr_t>(library.base) + (at & ~(size_t) 3), reuse::changed(library.base, at),
                            (size_t) sysconf(_SC_PAGESIZE))) return PROTECTED;
    installed = true;
    return INSTALLED;
#endif
}

int installRules() {
#if !defined(__aarch64__)
    return UNSUPPORTED;
#else
    static bool installed = false;
    if (installed) return INSTALLED;
    Library library;
    dl_iterate_phdr(findLibrary, &library);
    if (!library.base) return NOT_LOADED;
    auto& api = rules::api;
    const auto resolve = [&](auto& function, const char* name) {
        function = reinterpret_cast<std::remove_reference_t<decltype(function)>>(exported(library, name));
        return function != nullptr;
    };
    if (!resolve(api.exec, "sqlite3_exec") || !resolve(api.createFunction, "sqlite3_create_function_v2") ||
        !resolve(api.valueText, "sqlite3_value_text") || !resolve(api.valueInt64, "sqlite3_value_int64") ||
        !resolve(api.resultInt, "sqlite3_result_int") || !resolve(api.step, "sqlite3_step")) return NOT_FOUND;
    // Exports are one jump away from the function that Messenger itself calls.
    auto at = reinterpret_cast<uintptr_t>(api.step);
    const uint32_t first = *reinterpret_cast<uint32_t*>(at);
    if ((first >> 26) == 5) at += receipts::signExtend(first & 0x3ffffff, 26) * 4;
    const int result = replaceFunction(at, reinterpret_cast<void*>(rules::step), &api.step);
    installed = result == INSTALLED;
    return result;
#endif
}

// Returns 16 for each recorder and 1 for each uploader switched off, or a negative Result.
int installNoTelemetry() {
#if !defined(__aarch64__)
    return -UNSUPPORTED;
#else
    static std::mutex oneAtATime;
    const std::lock_guard<std::mutex> lock(oneAtATime);
    static int installed = 0;
    if (installed) return installed;
    Library library;
    dl_iterate_phdr(findLibrary, &library);
    if (!library.base) return -NOT_LOADED;
    telemetry::Sites sites;
    const auto base = reinterpret_cast<uintptr_t>(library.base);
    telemetry::findUploaders(library.base, 0x1000, library.size, &sites);
    telemetry::findRecorders(library.base, 0x1000, library.size, library.data, library.ranges, base, &sites);
    if (!sites.uploaderMatches && !sites.recorderMatches) return -NOT_FOUND;
    const size_t page = (size_t) sysconf(_SC_PAGESIZE);
    int done = 0;
    for (int i = 0; i < sites.recorderMatches; ++i) done += 16 * replaceInstruction(base + sites.recorders[i], telemetry::no, page);
    for (int i = 0; i < sites.uploaderMatches; ++i) done += replaceInstruction(base + sites.uploaders[i], telemetry::ret, page);
    installed = done;
    return done ? done : -PROTECTED;
#endif
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeSending_installNoReuse(JNIEnv*, jobject) {
    return installNoReuse();
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeTelemetry_install(JNIEnv*, jobject) {
    return installNoTelemetry();
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeReceipts_installReadSelf(JNIEnv*, jobject) {
    return installReadSelf();
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeEncoder_install(JNIEnv*, jobject) {
    return installAudioMode();
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeUnsend_install(JNIEnv*, jobject, jlong ownId) {
    __atomic_store_n(&unsendState.ownId, (uint64_t) ownId, __ATOMIC_RELEASE);
    __atomic_store_n(&rules::ownId, (uint64_t) ownId, __ATOMIC_RELEASE);
    return installKeepUnsent();
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeUnsend_kept(JNIEnv*, jobject) {
    return (jlong) __atomic_load_n(&unsendState.kept, __ATOMIC_ACQUIRE);
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeUnsend_keptPk(JNIEnv*, jobject, jlong number) {
    return (jlong) __atomic_load_n(&unsendState.pks[(uint64_t) number % 64], __ATOMIC_RELAXED);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeUnsend_installRules(JNIEnv*, jobject) {
    return installRules();
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeUnsend_connections(JNIEnv*, jobject) {
    return (jint) __atomic_load_n(&rules::ready, __ATOMIC_RELAXED);
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeUnsend_noted(JNIEnv*, jobject) {
    return (jlong) __atomic_load_n(&rules::noted, __ATOMIC_ACQUIRE);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_loukious_messengerplus_hooks_NativeUnsend_note(JNIEnv* env, jobject, jlong number) {
    const rules::Note& note = rules::notes[(uint64_t) number % rules::slots];
    char line[sizeof note.what + sizeof note.id + 2];
    snprintf(line, sizeof line, "%s|%s", note.what, note.id);
    return env->NewStringUTF(line);
}
