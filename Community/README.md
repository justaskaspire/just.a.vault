# Community Prompt Pack: prompts.chat

PromptVault bundles an offline snapshot of the community prompt dataset maintained by [f/prompts.chat](https://github.com/f/prompts.chat).

## Bundled location

- `android/app/src/main/assets/community/pack-01.json` through `pack-09.json`
- Automatically indexed into the app's local SQLite database on first launch (100% offline, no network permission).

## Dataset details

- **Prompt count:** 3,259 unique prompts
- **Types:** `TEXT` (2,844), `STRUCTURED` (394), `IMAGE` (21)
- **Fields:** `id`, `title`, `content`, `forDevs`, `type`, `contributor`
- **Source repository:** [f/prompts.chat](https://github.com/f/prompts.chat)
- **License for prompt content/data:** CC0 1.0 Universal, as stated by the source repository.

## Updating the snapshot

Replace the JSON files under `android/app/src/main/assets/community/`, bump `COMMUNITY_PACK_VERSION` in `android/app/src/main/java/com/satex/promptvault/PromptStore.java`, and rebuild the APK.
