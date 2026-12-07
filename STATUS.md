# STATUS

Ye project ki permanent memory hai. Har kaam, naye feature, aur update se pehle ise padho.

## Permanent Rule: No Stale-Branch Overwrites & Regressions
- Har naya PR ya feature hamesha `main` ke latest commit se shuru ho, ya merge se pehle `main` ko usme merge karo.
- Pichla PR merge hone ke baad hi naya PR banao.
- Files changed check karo, taaki jo bhi pehle ke fixes aur features ban chuke hain (chahe aaj ke hon ya aage aane wale naye features/updates hon), woh kabhi revert ya overwrite na hon.
- Har nayi file, naya feature, screen, aur chat thread ko ek hi connected system ka hissa maano—alag-alag chats ya folders ko alag mini-app samajh kar purana kaam mat bigado.
- Badlav se pehle batao kya update ho raha hai, aur kuch bhi bina poochhe delete mat karo.
- Merge sirf mere approval ke baad.

## Status log
- Profile and account (branch restore-profile-account): home screen avatar is photo-only (tap does nothing); the profile sheet no longer edits photo or name and hides Saved memory, Usage, Phone access, Delete all chats and About behind flags (PROFILE_EDIT_IN_SHEET, SHOW_ACCOUNT_OPTIONS, HOME_AVATAR_OPENS_ACCOUNT in MainActivity.kt, code kept); Settings has an ACCOUNT section with all of them. Drawer avatar opens Settings. These five commits were only on assistant-edits and never reached main, so they were re-applied on top of the current Settings design. Merged: not yet.
- Usage report text is English. CI uses gradle/actions/setup-gradle@v5.
