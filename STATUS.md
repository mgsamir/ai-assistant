# STATUS

Ye project ki permanent memory hai. Har kaam, naye feature, aur update se pehle ise padho.

## Permanent Rule: No Stale-Branch Overwrites & Regressions
- Har naya PR ya feature hamesha `main` ke latest commit se shuru ho, ya merge se pehle `main` ko usme merge karo.
- Pichla PR merge hone ke baad hi naya PR banao.
- Files changed check karo, taaki jo bhi pehle ke fixes aur features ban chuke hain (chahe aaj ke hon ya aage aane wale naye features/updates hon), woh kabhi revert ya overwrite na hon.
- Har nayi file, naya feature, screen, aur chat thread ko ek hi connected system ka hissa maano—alag-alag chats ya folders ko alag mini-app samajh kar purana kaam mat bigado.
- Badlav se pehle batao kya update ho raha hai, aur kuch bhi bina poochhe delete mat karo.
- Merge sirf mere approval ke baad.

## Permanent Rule: Code/Play Output Card
- Jab bhi chat mein HTML/SVG/JS se chalne wala output aaye — game, app, website, widget, kuch bhi — uska code-block card ek toggle ke saath aaye: **Code** (jo abhi hai, syntax-highlighted) aur **Play** (sandboxed live preview, static screenshot nahi).
- Kotlin/Python/bash jaisi languages jo phone par seedhe nahi chal sakti, unke liye sirf Code + Expand/copy rahega — Play tab sirf HTML/SVG/JS block par.
- Play preview hamesha sandboxed rahe (file/content access band, external links system browser mein khulein) kyunki ye AI-generated/untrusted code hai.

## Security shields (owner's checklist, tracked here since memory doesn't persist across tools)
Done, merged to main:
- Tool & Automation Shield -- ToolShield.kt, PR #57.
- Prompt Injection Shield -- PromptGuard.kt. PR #57-era version only guarded the background Learning
  pipeline (LearningWorker, KnowledgeLibrary). PR #58 extended it to the live, same-turn tool paths too:
  Providers.brave() (web_search), News.headlines() (get_news) and Research.run() now scan every
  snippet/page/article before it reaches the model's prompt, and log detections via PromptGuard.logDetection.
  Known residual gap: KnowledgeUpdater.research() still calls Providers.brave() without a Context, so its
  own detections aren't logged (lower risk -- its output already goes through UpgradeManager's approval
  queue before anything executes).
- Secrets & API Key Shield -- every API key + the GitHub token were already Keystore-encrypted via
  ApiKeys/GitHubToken. PR #59 found and fixed the one exception: the Lab secret (X-Lab-Secret header to
  the user's own LAN lab server) was in plain SharedPreferences. Now goes through ApiKeys like everything
  else; any previously-saved plain value auto-migrates (encrypts) the first time it's read.
- File, Media & Malware Shield -- Security.kt/CodeScan.kt/VtScan.kt already VirusTotal-check every
  *installed* app. PR #64 extended VirusTotal checking to files the user *attaches* in chat, which
  aren't installed so that path never ran for them: AppReport.buildFromArchive() (attached APK --
  chat attach and the APK-checker screen) and MainActivity.readPicked()'s big-unsupported-file
  description (VtScan.checkFile(), a direct synchronous hash lookup). Known residual gap: images and
  small (<=8 MB) non-APK/PDF/audio/video/text attachments still go straight through with no hash check
  (they're sent inline, not described) -- flagged, not fixed, to avoid hashing every photo in this PR.
- Approval Gate for self-upgrade -- traced every caller of GitHubUpgrader.draftAndApprove(): the
  Upgrades screen's "Approve / create PR" button was fine (a real on-screen tap). But Assistant.kt's
  approve_upgrade chat/voice tool called draftAndApprove() DIRECTLY, with no human confirmation at all --
  the model could approve and open a real GitHub PR just by fuzzy-matching a title, unlike
  run_phone_command/confirm_phone_command which require an actual AlertDialog tap first. Fixed in the
  same style as SecurityManager's CONFIRM-command gate: UpgradeManager now has its own
  requestUpgradeApproval/verifyUpgradeApproval/consumeVerifiedUpgradeApproval (5-min TTL, single-use,
  verify callable only from a real tap). approve_upgrade now only raises an onUpgradeApprovalRequest
  on-screen dialog (MainActivity); only that dialog's own "Approve" tap can run draftAndApprove(). The
  tool's reply to the model now says a confirmation prompt appeared and chat/voice "yes" doesn't approve it.
- Learning & Memory Shield quarantine -- PromptGuard already scanned the Learning pipeline's page text
  and brain summaries, but two gaps remained: (1) KnowledgeUpdater's raw Providers.brave() search
  results went into an UpgradeManager proposal with ZERO PromptGuard scanning; (2) even scanned,
  cleaned content could become a visible, notifying, Approve/Deny-able Upgrade Request the instant it
  was learned, with no separate review step. Fixed by adding a "quarantined" status to
  MemoryManager.Upgrade: UpgradeManager.propose() now re-scans title+reason+description field-by-field
  (closing gap 1 for free, since KnowledgeUpdater's results flow through description) for any proposal
  whose source touched the internet (SOURCE_INTERNET/SOURCE_BOTH; a pure SOURCE_REPO self-audit is
  unaffected). A hard-blocked field means the proposal is never stored at all; anything else is stored
  CLEANED but "quarantined" -- invisible to pending()/notifications/list_upgrades/approve_upgrade/
  GitHubUpgrader until the owner taps "Release for review" on the Upgrades screen itself (a new section
  there, Deny-or-Release only, no Approve/create-PR button). A new QuarantineNotifier tells the owner
  when items are waiting. research_upgrades' tool description and reply text now say "quarantined",
  not "added to Upgrades".
- Kill Switch -- a new "SAFETY" switch at the top of Settings (KillSwitch.kt holds the flag). While ON:
  ToolShield.gate() refuses EVERY model/voice tool call (web_search, run_phone_command, send_sms,
  approve_upgrade, literally everything -- this is the single choke point every tool already passes
  through); LearningWorker's daily self-learning job exits immediately without reading anything;
  GitHubUpgrader.draftAndApprove() refuses even a genuine Upgrades-screen tap; VtScan's background
  installed-app scan queue stops making VirusTotal calls. None of the existing per-feature gates
  (SecurityManager's CONFIRM dialog, the Approval Gate, Learning & Memory quarantine, ToolShield's own
  rate limiting) were replaced -- this sits above all of them as one more override, OFF by default, and
  only the owner's own Settings toggle tap can flip it either way. Not covered (accepted, narrow,
  noted so it isn't mistaken for complete): VtScan.checkFile()'s one-off synchronous lookup for a file
  the owner just attached in chat or on the APK-checker screen -- that's a direct response to the
  owner's own in-the-moment action, not autonomous automation, so it still runs while the switch is on.

- Repo-wide bug sweep (branch fix/repo-wide-bug-sweep): owner asked to check the whole repo for bugs
  and fix/merge anything found. Reviewed all 69 Kotlin files in 7 groups. Real bugs fixed:
  - LearningWorker.kt: the per-run self-upgrade cap (MAX_UPGRADES_PER_RUN=1) only counted "pending"
    proposals, but SOURCE_BOTH ideas from here always land "quarantined" (never "pending"), so the cap
    never actually fired -- every studied item in a run could propose an upgrade. Now counts
    quarantined + pending against the cap.
  - Models.kt: `id.endsWith("-latest") && false` -- the `&& false` made the "-latest" skip always
    false (operator precedence), so OpenAI's dated snapshot AND its "-latest" alias both showed up as
    separate model entries. Removed the dead `&& false`.
  - VtScan.kt: the background scan queue removed an item from the queue BEFORE checking `stopUntil`,
    so a VirusTotal rate-limit/auth error hit mid-run silently dropped that app's pending VT check
    instead of leaving it queued for retry. Check now runs before the dequeue.
  - MemoryManager.kt saveUpgrade(): the 100-item cap (`takeLast(100)`) could drop a still-open
    ("pending"/"quarantined") upgrade request the owner hadn't reviewed yet, not just old
    resolved ones. Now always keeps every open request and only trims resolved (approved/denied)
    history down to the cap.
  - MainActivity.kt: the Learning screen's "Learn now" button only checked `learning_enabled`, so
    with Kill Switch ON it said "Learning started in the background" even though LearningWorker
    silently no-ops. Now checks KillSwitch.isActive() too and says so.
  - Providers.kt brave(): page-fetch worker threads wrote into a plain array with no synchronization;
    the main thread could read a slot while a worker was still writing after the shared 6s join
    deadline passed. Switched to AtomicReferenceArray for a proper happens-before guarantee.
  - Assistant.kt: a dead top-level `WAKE` list (shadowed by the real one inside `class Assistant`,
    leftover from an earlier edit) removed; wake-word behavior unchanged.
  No file, feature or existing gate removed; only the bugs above touched.

Still open (backlog, do one at a time, PR + approval each):
- Advanced (optional, lower priority): Audit Log (partially there via MemoryManager/ToolShield logs, not
  reviewed end-to-end), Sandbox Execution, Source Trust Scoring, PII Redaction, Dependency Check,
  Anomaly/Rate Limit, RAG Poisoning Defense.

## Status log
- Profile and account (branch restore-profile-account): home screen avatar is photo-only (tap does nothing); the old profile sheet (showAccount) was removed because nothing opens it any more; Settings has an ACCOUNT section with photo, name, Saved memory, Usage, Phone access, Delete all chats and About. Drawer avatar opens Settings. These five commits were only on assistant-edits and never reached main, so they were re-applied on top of the current Settings design. Merged: not yet.
- Usage report text is English. CI uses gradle/actions/setup-gradle@v5.
- CI: Build APK also runs on pull requests into main, so the required `build` check reports on every PR (before this, PRs from branches without a push trigger waited forever).
- Free models per task fixed (Gemini/Groq/OpenRouter lists verified Dec 2026, router order, VirusTotal usage count) — branch fix-free-models, PR open, not merged.
- News (GNews 100/day, NewsData 200/day) skips a provider whose free cap is used; Pollinations usage counted — branch fix-free-models, PR #55.
- Gemini timeouts (branch fix-gemini-fallback): strong Gemini 3.x models now wait 25s (40s on high thinking) instead of 12s; after one times out the other strong models are skipped for that request and tried last for 5 minutes (GeminiOrder.kt), so a fast model answers right away. A model picked by hand is never reordered. The Summary says "Timed out" vs "No connection". Merged: not yet.
- Shizuku completed (branch shizuku-complete): ShizukuReader.kt and its `shizuku_check` chat tool already existed on main but never actually worked, because the manifest had no `ShizukuProvider` -- Shizuku's binder can never reach the app without it. Added: the manifest provider + a `moe.shizuku.privileged.api` queries entry, a `shizuku_request_permission` chat tool (asks via Shizuku's own on-screen prompt, grants nothing beyond the same fixed battery/storage/meminfo/uptime/third_party_apps checks), an optional Shizuku line in the `health_check` report, a safety-boundary line in docs/assistant-modules.md, and two new ShizukuReaderTest cases. No existing file, feature or test was removed. Merged: not yet, PR pending build-green + approval.
- APK crash fix (branch fix-apk-crash): attaching an APK in chat read the whole file into memory (OutOfMemoryError, not caught) and crashed the app. APK files now open the APK checker (streamed copy), other attachments are capped at 20 MB, and the picker thread catches Throwable.
- APK in chat (same branch fix-apk-crash): attaching an APK now scans it on the phone and attaches the report as text, so the assistant answers about it in the chat (like other chat assistants) instead of opening a separate report screen.
- File attach look (branch fix-apk-crash): attached non-image file shows as a big ChatGPT-style tile with grey X in the input; after sending, a file chip (icon + name) shows in the chat.
- Chat file chip is a rounded pill with chevron; if reading a picked file fails, an 'Upload failed / Unsent - Retry' chip shows and Retry runs it again (branch fix-apk-crash).
- APK scan supports any size (branch fix-apk-crash): dex files are read in 4 MB pieces instead of whole, no 30/60 MB skip, 3 minute time budget; failures show the Upload failed / Retry chip.
- Any file size (branch fix-apk-crash): picked files stream to disk. <=8 MB inline; bigger PDF/audio/video/text upload to Gemini Files API when sent (GeminiFiles.kt, up to ~5 min processing); other big files attach a text description (type, size, SHA-256). Big APKs scan on the phone. Nothing is read fully into memory.
- Upload card (branch fix-apk-crash): the moment a file or APK is picked, a card with spinner and 'Uploading...' shows above the message box; it turns into the normal file tile when ready. Send is blocked while uploading; X cancels.
- APK size (branch shrink-apk): the arm64-only / English-only filters were tried and then reverted on the owner's order; only the offline Brain system was removed. All CPU types and languages are kept. R8/minify NOT enabled.
- Offline model (Brain: MediaPipe on-device AI, download/import, Settings Brain section) removed completely on the owner's order; app uses API models only (branch shrink-apk, PR #61).
- Code/Play toggle for chat code blocks (branch feature/code-play-toggle, PR #62): any HTML, SVG or JS code block in chat (from CodeAgent or a normal reply) now shows a Code/Play segmented toggle in its card header instead of just "Expand". Code tab = existing syntax-highlighted view, unchanged. Play tab = sandboxed WebView (allowFileAccess/allowContentAccess off, http(s) links open in the system browser) that renders HTML live, wraps SVG in a minimal page, or wraps JS with a console.log output panel. Plain code (Kotlin/Python/etc.) unchanged: still Expand + copy, no Play. Only `MainActivity.kt` touched, 113 insertions / 5 deletions, nothing removed. CI build green. Merged: not yet, waiting for approval.
- Customize screen cleanup (branches `remove-customize-items`, `customize-hide-xmarked-items`, both merged to main via earlier PRs, plus PR #39): owner marked up two screenshots of the Customize screen to say which rows should stay and which should disappear from the UI only (code/functions kept). Removed from the Customize list (functions untouched, still reachable elsewhere where applicable -- e.g. Models/Account from the chat header icons): Models, Learning, Use chat memory toggle + View chat memory, Usage, API keys and settings, Account, Upgrades-card's Health check/Security log/Check an app/Threat Library/Test scripts rows. Plugins/Memory/Personality/Email/Calendar/Contacts/Passwords got emoji-style icons (🧩📖🎭✉️📅👤🔒) and "Coming soon" text to match a later reference screenshot; Wallet and Location from that screenshot were explicitly X-marked so they were NOT added.
- Customize: 'Chat history' row removed (branch remove-chat-history-from-customize, PR #70, merged): owner X-marked it in a follow-up screenshot. showChatHistory() function kept, just the Customize row removed.
- Settings screen + chat header cleanup (branch settings-hide-xmarked-rows, PR #71, merged): owner marked up Settings and the chat-header screenshot. Removed from Settings > ACCOUNT UI: Profile photo, Usage, Delete all chats, About; removed the whole VOICE section (Voice, Speech speed -- Voice row already lives in Customize). Your name, Saved memory, Phone access, Reply language kept (unmarked). Chat header's top-right profile avatar no longer added to the header view (it was already non-interactive, photo-display-only -- see the profile/account log entry above); avatarImg/avatarTxtV objects kept alive so updateGreet() still runs without crashing. No function (showUsage, showAccess, showMemory, Chats.clearAll, Voice.cur, pick, etc.) deleted -- only these UI trigger rows/the header avatar view.
- Settings: 'Saved memory' and 'Reply language' rows removed (branch settings-remove-memory-lang-rows, PR #72, merged): follow-up owner request on top of PR #71. Removed Settings > ACCOUNT's 'Saved memory' row (showMemory() kept, still reachable from Customize) and the whole LANGUAGE section (header + 'Reply language' row). The 'lang' SharedPreferences key and its picker dialog had no other UI entry point, so that setting is now unreachable from the UI, but no function was deleted.
- Speech speed moved into Voices screen (branch voices-add-speech-speed, PR #73, merged): owner wanted the 'Speech speed' slider PR #71 removed from Settings brought back, but inside Customize > Voices (showVoices()) instead of Settings, since Voice selection already lives there. Added a 'SPEED' section + slider dialog at the bottom of showVoices(), reusing the same `tts_rate` SharedPreferences key that Assistant.kt's TTS engine already reads (`tts.setSpeechRate(prefs.getFloat("tts_rate", 1f))` -- that line was never removed, only the Settings-screen UI for it was). No other screen touched.
- Customize > Plugins turned into a real API-key "Connect" system (branch plugins-api-key-connect-system, PR #74): owner wanted all the service API keys moved out of Settings into Customize > Plugins, built like a plugin-connect flow -- enter a key, tap Connect to confirm, Remove to disconnect before adding a different one. Added `showPlugins()` (new function, right before showModelMenu()): one card per `ApiKeys.all` entry (Gemini, Groq, OpenRouter, Brave Search, VirusTotal, Pollinations, GNews, NewsData.io) showing Connected/Not connected, tap opens a dialog with Connect (ApiKeys.set, same Keystore encryption as before) and, if already connected, Remove (ApiKeys.remove). Customize screen's Plugins row now opens showPlugins() instead of the old "Coming soon" dialog and shows "N connected" / "Not connected" instead of a static label. Removed from Settings: the "API KEYS" header + the `ApiKeys.all.forEach { keyRow(...) }` loop + its explanatory paragraph -- nothing else in Settings touched. keyRow() itself was NOT deleted (Lab secret in the LAB section still calls it), and Keys.kt (ApiKeys.get/has/set/remove, encryption) was not changed at all, so every place that reads a key (Gemini calls, Groq, Brave search, VirusTotal, GNews/NewsData headlines, etc.) keeps working exactly as before -- only where you connect/manage the key moved.
- Customize: Passwords, Contacts, Access permanently removed (branch customize-remove-passwords-access-contacts, PR #75): owner said all three were useless and to delete them for real, not just hide from UI. Passwords and Contacts were pure "Coming soon" placeholders (an inline showComingSoon() call, no dedicated function) -- deleted outright; their card now only has Email/Calendar. The standalone "Access" row/card was removed from Customize, but showAccess() itself (the real Microphone/Contacts/Phone calls/Notifications permission-status screen) was asked about first and kept, because Settings > "Phone access" still calls the same function -- confirmed with the owner before merging, deleting only the Customize entry point. Merged.
- Plugins: Gemini/ChatGPT-style tool-calling architecture (branch plugins-tool-calling-architecture, PR #76): owner wanted a proper tool-calling/plugin system inside Customize > Plugins, like Gemini/ChatGPT plugins. Added `Plugins.kt` -- a registry of all 47 function_declarations from Assistant.kt's `tools()` (the main chat's existing Gemini native function-calling list), grouped into 10 categories (Phone & apps, Calling & messages, Device & monitoring, Internet & info, Memory, Assistant control, Security, Lab (your PC), Code / GitHub, Upgrades), each with a per-tool on/off flag in SharedPreferences, default ON for all (no behavior change unless the owner turns something off). `Assistant.kt`'s `tools()` now filters the function list by this registry right before sending it to Gemini -- an OFF tool's declaration is never sent, so the model can never call it; the `when (name)` dispatcher was not touched, only the declaration list. `showPlugins()` now has two sections: CAPABILITIES (new -- a Switch per tool, grouped) and CONNECTED SERVICES (the PR #74 API-key Connect/Remove system, unchanged). Explicitly NOT included (per owner's own instruction / the assistant's own earlier refusal in chat): WhatsApp/Instagram chat-reading, and movie/anime search-and-download-from-a-website (piracy-automation concern, already discussed with the owner). CodeAgent.kt's separate Code-screen tool-calling system is untouched. Nothing deleted. Merged.
- Live mode: fix premature cut-in via VAD tuning (branch live-fix-turn-taking, PR #77): owner complained Live (voice) mode sometimes replies very late or stays silent, and sometimes cuts in mid-sentence before he finishes talking -- less natural than Google's own Gemini app. Checked Google's Live API reference (ai.google.dev/api/live): `LiveSession.kt`'s `setupJson()` never set `realtimeInputConfig`, so Gemini was using its documented DEFAULT `endOfSpeechSensitivity` of HIGH ("ends speech more often") -- i.e. a short pause was being read as "done talking," matching the early-cutoff complaint exactly. Added an explicit `realtimeInputConfig.automaticActivityDetection`: `endOfSpeechSensitivity: END_SENSITIVITY_LOW` (don't end the turn on a short pause), `silenceDurationMs: 500` (explicit, so replies still come promptly), `startOfSpeechSensitivity: START_SENSITIVITY_HIGH` (barge-in/interrupt still picked up fast), `prefixPaddingMs: 200` (don't clip the first syllable). The `MODELS` fallback list was NOT reordered -- which Live model is actually fastest needs the owner's own phone test first. Only `LiveSession.kt` touched, 14 lines added, nothing removed.
  - Follow-up on the same branch/PR: owner also said reply timing itself still varies (sometimes very late, sometimes fast) -- that part is genuine model/network latency and can't be forced from code, but a real UI bug was found alongside it: during a voice turn, once the user stopped talking, the screen kept showing "Listening..." the whole time Gemini was generating its reply -- "Thinking..." never fired for voice (only for the text-chat path via sendText()), so a slow reply looked like the app was stuck. Added a mic-silence timer in the mic loop (~40ms/frame): once `!speaking` and mic silence reaches the same 500ms `silenceDurationMs` used for VAD, shows mode(2) "Thinking..." until the AI's audio actually starts (mode(3) "Speaking...") or the user talks again (back to mode(1) "Listening..."). Doesn't reduce actual reply latency, just makes the wait legible instead of looking frozen. 31 more lines in `LiveSession.kt`, nothing removed. Merged.
- Risk heads-up in the persona (branch risk-warning-persona): owner wanted a "conflict warning" like William warning Niko about sensors/oxygen, as ADVICE ONLY. Added one line to `PERSONA` in `Assistant.kt` (right after the "Follow the user's instructions directly" line; no other persona line touched): when a request looks risky for the owner's own phone/data/accounts/money/work/app, the assistant opens with a short 1-3 line heads-up that names the concrete risk, then does what he asked in the same reply. It never refuses or stalls because of the risk, never repeats the warning, and does not warn at all when there is no real risk. The existing safety lines in the persona (no malware, no harm to others, no minors, Defensive Security Analyst rules, confirm-before-irreversible-action) and all code-level guards (ToolShield, SecurityManager, approval queues) are unchanged. Limit: the underlying model (Gemini/Groq/OpenRouter) can still decline some content on its own; a persona line cannot override that. 1 line in `Assistant.kt` + this entry. Merged: not yet, waiting for approval.
- Learning screen: self-learning settings moved into a 3-dot menu (branch learning-3dot-self-learning-settings, PR #79): owner sent a reference screenshot of a 3-dot menu style plus the Learning screen with "Self-learning" through "Refresh" circled (Self-learning toggle, "Learn with API models" toggle, Today's report, Interests, YouTube channels it follows, Learn now/Refresh). Asked for a matching 3-dot on the Learning screen with that circled block moved inside it. Added a 3-dot (`icon(9, ...)`, same style as ImageStudio's viewer) to `showLearningScreen()`'s top bar; tapping it opens new `showSelfLearningSettings()` (via the existing `subScreen()` helper, like `showMemory()`/`showPlugins()`) holding that entire block, moved verbatim with its own `draw()`/switches -- nothing deleted, nothing behaves differently, just relocated. Learning screen's main view now opens straight to "Knowledge Library" (search box + topic/source/session tree). Only `MainActivity.kt` touched, 78 insertions / 49 deletions (a move, not new logic). Merged: not yet, waiting for approval.
