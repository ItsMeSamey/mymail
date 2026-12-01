# Demo Backend

This module provides a self‑contained, offline backend implementation used by the app to showcase and manually test
email UI and flows without connecting to a real mail server. It implements the Backend API and loads demo data from
resources bundled with the library.

## What it does

- Exposes a Backend that
  - returns a predefined folder list
  - supports basic sync of message lists
  - supports threaded conversations (based on standard Message-Id, In-Reply-To, and References headers)
  - pretends to move/copy/upload messages successfully
  - sends messages by handing them to the app storage layer (no network)
- Loads folders and messages from `app/src/demoMail/resources/mailbox`.

## How data is organized

- Folder tree definition: `app/src/demoMail/resources/mailbox/contents.json`
  - Describes folders by `serverId`, display name, type (INBOX, SENT, …), and a list of `messageServerIds` per folder.
  - Supports nested folders through the `subFolders` field. The backend flattens nested folders internally so they show up as "Parent/Child" names.
  - Special folders (Inbox, Drafts, Sent, Spam, Trash, Archive) are ensured to always exist.
- Messages: EML files in `app/src/demoMail/resources/mailbox/<folderServerId>/<messageServerId>.eml`
  - Example: `app/src/demoMail/resources/mailbox/inbox/intro.eml` corresponds to `folderServerId=inbox` and `messageServerId=intro`.

Key classes

- DemoBackend: Backend implementation wired to simple commands.
- DemoStore: In‑memory source of truth backed by resources.
- DemoDataLoader: Reads contents.json and parses .eml files into Message objects.

Limitations (by design)

- No real network access; search, part fetching, and some operations are not implemented and will throw.
- Push is not supported.
- Only data found in contents.json and the matching .eml files is available.

The app includes the offline backend in its debug, daily, delivery and isolated QA builds. Variant-specific bindings control demo account discovery.

## Editing demo content

1) Add a new message
- Place your EML file at: `app/src/demoMail/resources/mailbox/<folderServerId>/<yourMessageId>.eml`
- Run `python3 scripts/update-demo-mailbox.py` to regenerate `app/src/demoMail/resources/mailbox/contents.json`.

2) Add a new folder (optionally nested)
- Create the corresponding directory under `app/src/demoMail/resources/mailbox/<yourFolderServerId>/` and place the `.eml` files inside it.
- Then run `python3 scripts/update-demo-mailbox.py` to update `contents.json`.

### Threaded messages

Threading is supported by the app when messages include standard headers. The demo backend simply exposes the messages; the UI groups them into threads.

To create a conversation thread in a folder:

- Give each message a unique `Message-Id` header.
- For replies, set `In-Reply-To` to the `Message-Id` of the parent message.
- Maintain a `References` header that contains the chain of ancestor `Message-Id`s (root first, then each reply). Many clients do this automatically; for demo EMLs, edit the headers manually.
- Place all messages of a thread in the same folder.
- Subject prefixes like `Re:` are optional and not used for threading.

Example headers in a reply message:

```
Message-Id: <reply-2@example.test>
In-Reply-To: <root-1@example.test>
References: <root-1@example.test>
```

Notes and limitations for threads:

- Cross-folder threading is not supported by the demo backend; keep a thread’s messages in one folder.
- The backend does not infer threads from filenames or `messageServerIds`; only the MIME headers control threading.

