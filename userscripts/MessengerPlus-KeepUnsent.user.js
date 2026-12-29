// ==UserScript==
// @name         Messenger Plus — Keep unsent messages
// @namespace    io.github.loukious.messengerplus
// @version      2.0.0
// @description  Keep messages other people unsend, in encrypted and regular chats, with a red mark and the time.
// @author       Loukious
// @license      GPL-3.0
// @match        https://www.messenger.com/*
// @match        https://messenger.com/*
// @match        https://www.facebook.com/messages
// @match        https://www.facebook.com/messages/*
// @match        https://facebook.com/messages
// @match        https://facebook.com/messages/*
// @run-at       document-start
// @noframes
// @inject-into  page
// @sandbox      JavaScript
// @grant        unsafeWindow
// @grant        GM_getValue
// @grant        GM_setValue
// @grant        GM_listValues
// @grant        GM_deleteValue
// @grant        GM_registerMenuCommand
// ==/UserScript==

/*
 * Messenger draws its chats from an in-memory database, and every message passes
 * through that database's write hooks. An unsend arrives there as a "deleted"
 * row, which we replace with the original.
 *
 * Regular chats: the deleted row reuses the original's id.
 * Encrypted chats: the original is removed, and the deleted row has the id of the
 * unsend itself. It keeps the original's sender and millisecond timestamp.
 */
(() => {
    'use strict';

    const page = typeof unsafeWindow === 'undefined' ? window : unsafeWindow;
    const MAX_KEPT = 200, MAX_SEEN = 5000, MAX_REPAIRS = 25;
    const RECOVERY_WINDOW = 7 * 60 * 60 * 1000;

    const seen = new Map();         // message id -> original row
    const seenAt = new Map();       // thread, sender and time -> message id
    const attachments = new Map();  // message id -> Map(attachment id -> row)
    const unsent = new Set();       // ids whose later writes describe the notice, not the original
    const kept = new Map();         // id of the original or of its notice -> saved record
    const marks = new Map();        // message id -> time unsent
    const repairs = new Map();      // notice id -> number of attempts
    const pending = new Map();      // notice id -> deleted row
    let db, me, I64, ReQL, storageKey, sheet, scheduled, toast, toastTimer;
    let state = 'waiting for Messenger';

    const load = name => page.require(name);
    const warn = (what, error) => console.warn(`[Messenger Plus] ${what}`, error);
    const isEncrypted = id => id.includes('@');

    // --- Saved unsent messages, in the userscript manager's own storage ---

    // Messenger's 64-bit numbers are tagged arrays, and JSON would drop the tag.
    const encode = value => JSON.stringify(value, (_, v) => Array.isArray(v) && v._tag === 'i64' ? { $i64: I64.to_string(v) } : v);
    const decode = text => JSON.parse(text, (_, v) => v && typeof v === 'object' && '$i64' in v ? I64.of_string(v.$i64) : v);

    function readSaved() {
        try {
            return decode(GM_getValue(storageKey, '[]'));
        } catch (error) {
            warn('Could not read saved messages', error);
            return [];
        }
    }

    function index(record) {
        kept.set(record.row.messageId, record);
        kept.set(record.noticeId, record);
        marks.set(record.row.messageId, record.time);
    }

    function save(records) {
        records.forEach(index);
        // Disappearing messages stay in memory only.
        const lasting = records.filter(({ row }) => !row.ephemeralDurationInSec || I64.is_zero(row.ephemeralDurationInSec));
        if (!lasting.length) return;
        // Read again first, so that two open tabs don't overwrite each other.
        const all = new Map([...readSaved(), ...lasting].map(record => [record.row.messageId, record]));
        GM_setValue(storageKey, encode([...all.values()].sort((a, b) => a.time - b.time).slice(-MAX_KEPT)));
    }

    // --- Watching the message table ---

    const positionOf = row => [row.threadKey, row.senderId, row.primarySortKey].map(I64.to_string).join('|');

    function trim(map) {
        if (map.size > MAX_SEEN) map.delete(map.keys().next().value);
    }

    function observe(table, row) {
        if (!row?.messageId) return;
        const id = row.messageId;
        if (table === 'attachments') {
            if (unsent.has(id)) return;
            if (!attachments.has(id)) attachments.set(id, new Map());
            attachments.get(id).set(row.attachmentFbid, row);
            trim(attachments);
        } else if (table === 'messages') {
            if (row.isAdminMessage || !row.senderId || I64.to_string(row.senderId) === me) return;
            if (row.isUnsent) {
                unsent.add(id);
                pending.set(id, row);
                schedule();
            } else if (!unsent.has(id)) {
                seen.set(id, row);
                seenAt.set(positionOf(row), id);
                trim(seen);
                trim(seenAt);
            }
        }
    }

    function watch() {
        const hooks = Object.values(db.tables.messages)
            .find(value => value && typeof value === 'object' && value.beforeAdd && value.beforePut && value.beforeUpsert);
        if (!hooks) throw new Error('Messenger’s database hooks were not found');
        const { map } = load('PromiseOrValue');
        for (const name of ['beforeAdd', 'beforePut', 'beforeUpsert']) {
            const original = hooks[name];
            hooks[name] = event => map(original(event), row => {
                try {
                    observe(event.tableName, row);
                } catch (error) {
                    warn('Could not read a change', error);
                }
                return row;
            });
        }
    }

    // --- Putting the original back ---

    const hasContent = (row, files) => Boolean(row.text || row.stickerId || files.length);

    function remembered(notice) {
        const id = seen.has(notice.messageId) ? notice.messageId : seenAt.get(positionOf(notice));
        const row = seen.get(id);
        if (!row) return null;
        const files = [...(attachments.get(id)?.values() || [])];
        return hasContent(row, files) ? { row, attachments: files } : null;
    }

    // Messenger keeps the original of a deleted encrypted message on this device
    // for six hours, for abuse reports. That covers unsends made while it was closed.
    async function recoverable(notices) {
        const found = new Map();
        // These only run when first needed, so load them once they have arrived.
        await modulesReady(['WebReverbDB', 'MpsMessageToBridge', 'MAWBridgeNewMsgHandler', 'MAWBridgeNewMediaHandler', 'MAWBridgeNewXMAHandler'],
            (module, name) => module && load(name));
        // Messenger closes this once its worker takes over. It reopens when read.
        const store = await load('WebReverbDB').whenWebReverbReady();
        const deleted = await store.runInTransaction(['deleted'], 'readonly',
            tx => tx.stores.deleted.readIndexRange('deletionTimestampMs', { greaterThan: [Date.now() - RECOVERY_WINDOW] }),
            'messenger-plus');
        const byNotice = new Map(deleted.filter(entry => entry.payload && !entry.supplementalKey)
            .map(entry => [`${entry.threadId}.${entry.deletionMessageId}`, entry]));
        for (const notice of notices) {
            const entry = byNotice.get(notice.messageId);
            const message = entry && load('MpsMessageToBridge').mpsFullMessagetoBridge({
                supplementalProtobufs: new Map(),
                tags: [],
                toplevelProtobuf: {
                    messageId: entry.deletedMessageId,
                    payload: entry.payload,
                    senderId: I64.to_string(notice.senderId),
                    threadId: entry.threadId,
                    timestampMs: entry.timestampMs,
                },
            });
            if (message?.topLevel?.kind === 'bridgeMsg') found.set(notice.messageId, message);
        }
        return found;
    }

    // Use Messenger's own code to turn a recovered message into database rows.
    async function insertRecovered(tx, message, threadKey) {
        await load('MAWBridgeNewMsgHandler').callWithoutWaitingForAnything(tx, message.topLevel.value, threadKey);
        for (const { kind, value } of message.supplementals) {
            const handler = { bridgeMedia: 'MAWBridgeNewMediaHandler', bridgeXMA: 'MAWBridgeNewXMAHandler' }[kind];
            if (handler) await load(handler).callWithoutWaitingForAnything(tx, value, threadKey);
        }
        return message.topLevel.value.msgId;
    }

    async function removeNotice(tx, row) {
        await tx.messages.delete(row.threadKey, row.timestampMs, row.messageId);
        const cards = await ReQL.toArrayAsync(ReQL.fromTableAscending(tx.attachments).getKeyRange(row.threadKey, row.messageId));
        for (const card of cards) await tx.attachments.delete(card.threadKey, card.messageId, card.attachmentFbid);
    }

    // Encrypted notices are dated like the original, but their id holds the time
    // of the unsend. Regular chats store it separately.
    function unsentTime(notice) {
        let time = 0;
        if (!isEncrypted(notice.messageId)) time = notice.unsentTimestampMs ? I64.to_float(notice.unsentTimestampMs) : 0;
        else if (/\.\d+$/.test(notice.messageId)) time = Number(BigInt(notice.messageId.split('.').at(-1)) >> 22n);
        return time > 1e12 && time < Date.now() + 60000 ? time : Date.now();
    }

    async function restore(notice, original, message) {
        const noticeId = notice.messageId;
        let id;
        await db.runInTransaction(async tx => {
            const current = await tx.messages.index('messageId').get(noticeId);
            if (!current?.isUnsent) return;
            if (original) {
                await removeNotice(tx, current);
                await tx.messages.put(original.row);
                for (const file of original.attachments) await tx.attachments.put(file);
                id = original.row.messageId;
            } else {
                const restored = await insertRecovered(tx, message, current.threadKey);
                // Messenger refuses expired messages. Leave its notice in that case.
                if (!await tx.messages.index('messageId').get(restored)) return;
                await removeNotice(tx, current);
                id = restored;
            }
        }, 'readwrite', 'ui', undefined, 'messenger-plus');
        if (!id) return;
        const row = original?.row || seen.get(id);
        if (row && !kept.has(noticeId)) {
            const files = original?.attachments || [...(attachments.get(id)?.values() || [])];
            save([{ row, attachments: files, noticeId, time: unsentTime(notice) }]);
            notify('Unsent message kept');
        }
        unsent.add(id);
        paint();
    }

    async function repair(notices) {
        const missing = [];
        for (const notice of notices) {
            const original = kept.get(notice.messageId) || remembered(notice);
            if (original) await restore(notice, original).catch(error => warn('Could not restore a message', error));
            else if (isEncrypted(notice.messageId)) missing.push(notice);
        }
        if (!missing.length) return;
        const recovered = await recoverable(missing);
        for (const notice of missing) {
            const message = recovered.get(notice.messageId);
            if (message) await restore(notice, null, message).catch(error => warn('Could not restore a message', error));
        }
    }

    function schedule() {
        if (scheduled || !db) return;
        scheduled = true;
        // Wait for the current write to finish. Photos follow their message.
        setTimeout(() => {
            scheduled = false;
            const notices = [...pending.values()].filter(({ messageId }) => {
                const attempts = (repairs.get(messageId) || 0) + 1;
                repairs.set(messageId, attempts);
                return attempts <= MAX_REPAIRS;
            });
            pending.clear();
            repair(notices).catch(error => warn('Could not check Messenger’s deleted messages', error));
        }, 0);
    }

    // --- Display ---

    // Styling by message id leaves Messenger's own elements untouched.
    function paint() {
        if (!sheet) {
            sheet = new page.CSSStyleSheet();
            document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet];
        }
        const format = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });
        sheet.replaceSync([...marks].map(([id, time]) => {
            const row = `[data-message-id=${JSON.stringify(id)}]`;
            return `${row}{box-shadow:inset 3px 0 #ed4358}
                ${row}::after{content:${JSON.stringify(`Unsent · ${format.format(time)}`)};align-self:flex-start;margin:2px 0 6px 56px;color:#ed4358;font:600 12px system-ui}`;
        }).join('\n'));
    }

    function notify(text) {
        if (!document.body) return;
        toast?.remove();
        clearTimeout(toastTimer);
        toast = document.createElement('div');
        toast.textContent = `Messenger Plus · ${text}`;
        toast.setAttribute('role', 'status');
        toast.style.cssText = 'position:fixed;z-index:2147483647;bottom:24px;left:50%;transform:translateX(-50%);background:#222;color:#fff;border-left:4px solid #ed4358;border-radius:10px;padding:12px 16px;font:14px system-ui;pointer-events:none';
        document.body.append(toast);
        toastTimer = setTimeout(() => toast.remove(), 4000);
    }

    // --- Start ---

    async function start() {
        I64 = load('I64');
        ReQL = load('ReQL');
        me = String(load('CurrentUserInitialData').USER_ID);
        storageKey = `kept:${me}`;
        const database = await load('LSDatabaseSingleton').LSDatabaseSingleton;
        // Version 1 saved every incoming message. Those copies are no longer needed.
        for (const key of GM_listValues()) if (key.startsWith('mplus:1:')) GM_deleteValue(key);
        readSaved().forEach(index);
        db = database;
        watch();
        paint();
        const { maybeUnvaultDbRow } = load('ReStoreVaulting');
        for (const table of ['attachments', 'messages']) {
            const rows = await ReQL.toArrayAsync(ReQL.fromTableAscending(db.tables[table]));
            for (const row of rows) observe(table, maybeUnvaultDbRow(row, table));
        }
        state = 'running';
        console.info('[Messenger Plus] Keeping unsent messages');
    }

    function fail(error) {
        state = 'not working';
        warn('Could not start', error);
        notify('Can’t keep unsent messages. Messenger may have changed.');
    }

    // Wait for Messenger to load its own modules instead of loading them early.
    function modulesReady(names, isReady = module => module?.factoryFinished) {
        return new Promise(resolve => {
            const check = () => {
                try {
                    const modules = load('__debug').modulesMap;
                    if (names.every(name => isReady(modules[name], name))) return resolve();
                } catch { /* Not there yet. */ }
                setTimeout(check, 250);
            };
            check();
        });
    }

    GM_registerMenuCommand('Show status', () => {
        alert(`Messenger Plus is ${state}.\nUnsent messages saved: ${storageKey ? readSaved().length : 0}`);
    });
    GM_registerMenuCommand('Clear saved messages', () => {
        if (!confirm('Delete all unsent messages saved by Messenger Plus? Messenger will reload.')) return;
        for (const key of GM_listValues()) GM_deleteValue(key);
        location.reload();
    });

    modulesReady(['LSDatabaseSingleton', 'ReQL', 'I64', 'PromiseOrValue', 'ReStoreVaulting', 'CurrentUserInitialData'])
        .then(start)
        .catch(fail);
})();
