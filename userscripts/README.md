# Keep unsent messages on Messenger Web

When someone unsends a message, this userscript puts the original back in the chat, with a red bar and the time it was unsent. It works in encrypted and regular chats, and independently of the Android module. Messages you unsend yourself still disappear.

## Install

1. Install Tampermonkey or Violentmonkey. In Chrome, open the extension's details page and turn on **Allow User Scripts**, or scripts won't run.
2. Create a new script, replace the template with the contents of `MessengerPlus-KeepUnsent.user.js` and save it. If you have version 1, replace it.
3. Reload Messenger.

The manager's menu has a **Show status** command. It should say "Messenger Plus is running".

## How it works

Messenger draws its chats from a database in the page's memory. The script watches writes to that database, so it doesn't depend on the interface language or on the chat being open. When a "deleted" row arrives, it finds the original and puts it back:

- **Regular chats:** the deleted row has the same id as the original.
- **Encrypted chats:** the deleted row has a new id, but keeps the original's sender and timestamp.
- **Unsent while Messenger was closed (encrypted chats):** Messenger keeps the original on this device for six hours, for abuse reports. The script reads it from there when you open the chat.

## Limits

- Photos, videos, voice messages and files in encrypted chats may not load after an unsend, because Messenger erases its copy of the file. Text isn't affected.
- Media in regular chats is kept as a link, which stops working when Messenger expires it.
- In regular chats, messages unsent before Messenger loaded them can't be recovered.
- A recovered message that had been edited shows its first version.
- The chat list and replies to the message may still say it was deleted.
- On facebook.com, open or reload `/messages` directly. The script doesn't start if you get there from another Facebook page.
- It relies on Messenger's internal code, so a Messenger update can break it. It shows a notice if it can't start.

## Storage

Only messages that were unsent are saved, up to 200, in the userscript manager's storage. They are not encrypted there. Disappearing messages are never saved. The script makes no network requests. Use **Clear saved messages** in the manager's menu to delete them.
