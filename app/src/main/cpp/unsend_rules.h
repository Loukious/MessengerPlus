// Keeps unsent messages of regular chats. The server sends Messenger small
// programs that write to its database, so there is no fixed code to patch.
// Instead, temporary triggers on Messenger's own connections skip the write
// that turns someone else's message into an unsent one. Temporary triggers
// belong to one connection and are never stored in the database file.
#pragma once
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <string>

struct sqlite3;
struct sqlite3_stmt;
struct sqlite3_value;
struct sqlite3_context;

namespace rules {

struct Api {
    int (*exec)(sqlite3*, const char*, int (*)(void*, int, char**, char**), void*, char**);
    int (*createFunction)(sqlite3*, const char*, int, int, void*, void (*)(sqlite3_context*, int, sqlite3_value**),
                          void (*)(sqlite3_context*, int, sqlite3_value**), void (*)(sqlite3_context*), void (*)(void*));
    const unsigned char* (*valueText)(sqlite3_value*);
    int64_t (*valueInt64)(sqlite3_value*);
    void (*resultInt)(sqlite3_context*, int);
    int (*step)(sqlite3_stmt*);  // the original one
};

constexpr int idSize = 96;
constexpr int slots = 64;

struct Note {
    char what[12];
    char id[idSize];
    int64_t at;
};

inline Api api;
inline uint64_t ownId;
inline uint64_t kept;                 // number of messages kept so far
inline char keptIds[slots][idSize];   // number n is at n % slots
inline int64_t keptAt[slots];
inline uint64_t noted;
inline Note notes[slots];

inline int64_t millis() {
    timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return now.tv_sec * 1000LL + now.tv_nsec / 1000000;
}

inline const char* text(sqlite3_value* value) {
    const auto* result = reinterpret_cast<const char*>(api.valueText(value));
    return result ? result : "";
}

inline void note(const char* what, const char* id) {
    const uint64_t n = __atomic_load_n(&noted, __ATOMIC_RELAXED);
    Note& slot = notes[n % slots];
    snprintf(slot.what, sizeof slot.what, "%s", what);
    snprintf(slot.id, sizeof slot.id, "%s", id);
    slot.at = millis();
    __atomic_store_n(&noted, n + 1, __ATOMIC_RELEASE);
}

// mplus_other(sender): somebody else's message. False while the account is unknown.
inline void other(sqlite3_context* context, int, sqlite3_value** args) {
    const uint64_t own = __atomic_load_n(&ownId, __ATOMIC_RELAXED);
    api.resultInt(context, own != 0 && (uint64_t) api.valueInt64(args[0]) != own);
}

// mplus_kept(id): its unsend is being skipped.
inline void keep(sqlite3_context* context, int, sqlite3_value** args) {
    const char* id = text(args[0]);
    const uint64_t n = __atomic_load_n(&kept, __ATOMIC_RELAXED);
    snprintf(keptIds[n % slots], idSize, "%s", id);
    keptAt[n % slots] = millis();
    __atomic_store_n(&kept, n + 1, __ATOMIC_RELEASE);
    note("kept", id);
    api.resultInt(context, 1);
}

// mplus_recent(id): the rest of the same unsend may still be running.
inline void recent(sqlite3_context* context, int, sqlite3_value** args) {
    const char* id = text(args[0]);
    const uint64_t n = __atomic_load_n(&kept, __ATOMIC_ACQUIRE);
    int result = 0;
    for (uint64_t i = n > slots ? n - slots : 0; i < n; ++i) {
        if (millis() - keptAt[i % slots] < 10000 && !strncmp(keptIds[i % slots], id, idSize - 1)) result = 1;
    }
    api.resultInt(context, result);
}

// mplus_note(what, id): only remembers the order of events, for the log.
inline void remember(sqlite3_context* context, int, sqlite3_value** args) {
    char what[12];
    snprintf(what, sizeof what, "%s", text(args[0]));
    note(what, text(args[1]));
    api.resultInt(context, 1);
}

inline const char* const statements[] = {
    // Fails on every other database, and on connections that can't write.
    "SELECT is_unsent, sender_id, message_id, thread_key, is_admin_message FROM main.messages LIMIT 0",
    "CREATE TEMP TRIGGER IF NOT EXISTS mplus_unsend_update BEFORE UPDATE ON main.messages"
    " WHEN NEW.is_unsent AND NOT OLD.is_unsent AND NOT OLD.is_admin_message AND mplus_other(OLD.sender_id)"
    " BEGIN SELECT mplus_kept(OLD.message_id); SELECT RAISE(IGNORE); END",
    "CREATE TEMP TRIGGER IF NOT EXISTS mplus_unsend_insert BEFORE INSERT ON main.messages"
    " WHEN NEW.is_unsent AND EXISTS (SELECT 1 FROM main.messages AS m WHERE m.thread_key = NEW.thread_key"
    " AND m.message_id = NEW.message_id AND NOT m.is_unsent AND NOT m.is_admin_message AND mplus_other(m.sender_id))"
    " BEGIN SELECT mplus_kept(NEW.message_id); SELECT RAISE(IGNORE); END",
    "CREATE TEMP TRIGGER IF NOT EXISTS mplus_unsend_lost AFTER INSERT ON main.messages WHEN NEW.is_unsent"
    " BEGIN SELECT mplus_note('lost', NEW.message_id); END",
    // An unsend also attaches a card that says "... deleted a message" (kind 3069).
    "CREATE TEMP TRIGGER IF NOT EXISTS mplus_unsend_card BEFORE INSERT ON main.attachments"
    " WHEN NEW.xma_content_type = 3069 AND EXISTS (SELECT 1 FROM main.messages AS m WHERE m.thread_key = NEW.thread_key"
    " AND m.message_id = NEW.message_id AND NOT m.is_unsent AND NOT m.is_admin_message AND mplus_other(m.sender_id))"
    " BEGIN SELECT mplus_note('card', NEW.message_id); SELECT RAISE(IGNORE); END",
    "CREATE TEMP TRIGGER IF NOT EXISTS mplus_attachment_keep BEFORE DELETE ON main.attachments"
    " WHEN OLD.xma_content_type IS NOT 3069 AND mplus_recent(OLD.message_id)"
    " BEGIN SELECT mplus_note('att-kept', OLD.message_id); SELECT RAISE(IGNORE); END",
};

// For messages that were kept before the card was known.
inline const char* const removeCards =
    "DELETE FROM main.attachments WHERE xma_content_type = 3069 AND EXISTS (SELECT 1 FROM main.messages AS m"
    " WHERE m.thread_key = attachments.thread_key AND m.message_id = attachments.message_id"
    " AND NOT m.is_unsent AND NOT m.is_admin_message AND mplus_other(m.sender_id))";

inline bool run(sqlite3* db, const char* sql) { return api.exec(db, sql, nullptr, nullptr, nullptr) == 0; }

// Messenger can also catch up with an unsend by deleting the message and adding
// an unsent one. So what it deletes is remembered for a while, in temporary
// tables, and put back when that happens. Columns are named one by one, which
// keeps this working when Messenger adds some.
inline int addColumn(void* out, int count, char** values, char**) {
    auto& columns = *static_cast<std::string*>(out);
    if (count > 1 && values[1]) columns += (columns.empty() ? "\"" : ",\"") + std::string(values[1]) + "\"";
    return 0;
}

inline int seen(void* out, int, char**, char**) {
    *static_cast<bool*>(out) = true;
    return 0;
}

inline bool rememberDeleted(sqlite3* db) {
    bool done = false;
    api.exec(db, "SELECT 1 FROM temp.sqlite_master WHERE name = 'mplus_restore'", seen, &done, nullptr);
    if (done) return true;
    std::string m, a;
    api.exec(db, "PRAGMA main.table_info(messages)", addColumn, &m, nullptr);
    api.exec(db, "PRAGMA main.table_info(attachments)", addColumn, &a, nullptr);
    if (m.empty() || a.empty()) return false;
    const std::string same = " thread_key = NEW.thread_key AND message_id = NEW.message_id";
    const std::string sql[] = {
        "CREATE TEMP TABLE IF NOT EXISTS mplus_messages(" + m + ")",
        "CREATE TEMP TABLE IF NOT EXISTS mplus_attachments(" + a + ")",
        "CREATE TEMP TRIGGER IF NOT EXISTS mplus_save_message BEFORE DELETE ON main.messages"
        " WHEN NOT OLD.is_unsent AND NOT OLD.is_admin_message AND mplus_other(OLD.sender_id) BEGIN"
        " INSERT INTO mplus_messages(" + m + ") SELECT " + m + " FROM main.messages WHERE thread_key = OLD.thread_key"
        " AND timestamp_ms = OLD.timestamp_ms AND message_id = OLD.message_id;"
        " DELETE FROM mplus_messages WHERE rowid <= last_insert_rowid() - 300; END",
        "CREATE TEMP TRIGGER IF NOT EXISTS mplus_save_attachment BEFORE DELETE ON main.attachments"
        " WHEN OLD.xma_content_type IS NOT 3069 BEGIN"
        " INSERT INTO mplus_attachments(" + a + ") SELECT " + a + " FROM main.attachments WHERE thread_key = OLD.thread_key"
        " AND message_id = OLD.message_id AND attachment_fbid IS OLD.attachment_fbid;"
        " DELETE FROM mplus_attachments WHERE rowid <= last_insert_rowid() - 300; END",
        "CREATE TEMP TRIGGER IF NOT EXISTS mplus_restore BEFORE INSERT ON main.messages WHEN NEW.is_unsent"
        " AND NOT EXISTS (SELECT 1 FROM main.messages WHERE" + same + ")"
        " AND EXISTS (SELECT 1 FROM mplus_messages WHERE" + same + ") BEGIN"
        " SELECT mplus_kept(NEW.message_id); SELECT mplus_note('restored', NEW.message_id);"
        " INSERT INTO messages(" + m + ") SELECT " + m + " FROM mplus_messages WHERE" + same + " ORDER BY rowid DESC LIMIT 1;"
        " INSERT INTO attachments(" + a + ") SELECT " + a + " FROM mplus_attachments WHERE rowid IN"
        " (SELECT max(rowid) FROM mplus_attachments WHERE" + same + " GROUP BY attachment_fbid) AND NOT EXISTS (SELECT 1 FROM"
        " main.attachments AS old WHERE old.thread_key = NEW.thread_key AND old.message_id = NEW.message_id"
        " AND old.attachment_fbid IS mplus_attachments.attachment_fbid);"
        " DELETE FROM attachments WHERE" + same + " AND xma_content_type = 3069;"
        " SELECT RAISE(IGNORE); END",
    };
    for (const auto& statement : sql) if (!run(db, statement.c_str())) return false;
    return true;
}

// Returns whether this is Messenger's message database and the rules are in place.
inline bool apply(sqlite3* db) {
    if (!run(db, statements[0])) return false;
    // Registering again would interrupt statements that are being used.
    if (!run(db, "SELECT mplus_other(0), mplus_kept(0), mplus_recent(0), mplus_note(0, 0) LIMIT 0")) {
        constexpr int utf8AndHarmless = 1 | 0x200000;
        if (api.createFunction(db, "mplus_other", 1, utf8AndHarmless, nullptr, other, nullptr, nullptr, nullptr) ||
            api.createFunction(db, "mplus_kept", 1, utf8AndHarmless, nullptr, keep, nullptr, nullptr, nullptr) ||
            api.createFunction(db, "mplus_recent", 1, utf8AndHarmless, nullptr, recent, nullptr, nullptr, nullptr) ||
            api.createFunction(db, "mplus_note", 2, utf8AndHarmless, nullptr, remember, nullptr, nullptr, nullptr)) return false;
    }
    for (size_t i = 1; i < sizeof statements / sizeof *statements; ++i) {
        if (!run(db, statements[i])) return false;
    }
    if (!rememberDeleted(db)) note("no-restore", "");
    return true;
}

// The connections seen so far. A closed one's address can be used again and a
// rolled back transaction takes new triggers with it, so all are checked again
// now and then.
struct Connection {
    sqlite3* db;
    int64_t nextCheck;
    bool busy, ready;
};
inline Connection connections[24];
inline uint32_t ready;  // connections with rules

inline void check(sqlite3* db) {
    if (!db) return;
    Connection* found = nullptr;
    for (auto& entry : connections) {
        sqlite3* known = __atomic_load_n(&entry.db, __ATOMIC_ACQUIRE);
        if (known == db) { found = &entry; break; }
        if (known) continue;
        if (__atomic_compare_exchange_n(&entry.db, &known, db, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE) || known == db) {
            found = &entry;
            break;
        }
    }
    // SQLite lets one thread at a time use a connection, so `busy` only means
    // that this call comes from `apply` itself.
    if (!found || found->busy) return;
    const int64_t now = millis();
    if (now < found->nextCheck) return;
    found->busy = true;
    const bool ok = apply(db);
    if (ok && !found->ready) {
        __atomic_add_fetch(&ready, 1, __ATOMIC_RELAXED);
        run(db, removeCards);
    }
    found->ready = ok;
    found->nextCheck = now + (ok ? 5000 : 30000);
    found->busy = false;
}

// Runs in place of sqlite3_step. A statement starts with its connection.
inline int step(sqlite3_stmt* statement) {
    if (statement) check(*reinterpret_cast<sqlite3**>(statement));
    return api.step(statement);
}

}  // namespace rules
