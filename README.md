# SMS Cleaner (Android)

A texting app (conversations, chat view, send/receive, notifications, contact names) with a self-learning cleanup built in. Runs on your phone, entirely offline. Learns which texts you delete, puts look-alike texts in a cleanup bucket, and deletes them only when you tap **Go ahead**.

- Tap **Make SMS Cleaner your messages app** once; Android requires that for sending, receiving and deleting.
- Long-press a conversation or a text to delete it; received texts you delete are learned as junk.
- New texts that look like junk arrive with a silent notification.
- **Cleanup (N)** on the home screen shows how many texts are waiting in the bucket.
- Not supported: picture/group messages (MMS) and RCS chat. While this is your messages app, MMS are not received.

## Install
APK: `app/build/outputs/apk/debug/app-debug.apk` (Android 10+).
- USB: enable Developer options → USB debugging, then `adb install app/build/outputs/apk/debug/app-debug.apk`
- Or copy the APK to the phone and open it (allow "Install unknown apps").

Rebuild: `.\gradlew.bat testDebugUnitTest assembleDebug`

## How it learns
- Every time you open the app it compares your inbox with what it saw last time.
  - A text that **disappeared** → you deleted it → learned as junk.
  - A text still there **7 days** after the app first saw it → learned as keep.
  - Texts already in your inbox on first launch are never counted as keep (your inbox may be full of junk), but deleting them still teaches junk.
- Tapping **Go ahead** teaches junk from what you deleted, and keep from anything it bucketed that you unticked.
- The cleanup screen groups texts by how sure it is they're junk: **99%+**, **90%+**, **75%+**, **50%+** and **Under 50%**, then by sender inside each group. The 99%+ and 90%+ groups are ticked every time the app starts and every time it relearns. Ticking only selects; nothing is deleted until you confirm.
- Uninstalling erases what it learned. **Export** on the cleanup screen saves it to a file you pick; **Import** brings it back. Android's own backup also keeps it.
- In search, long-press a conversation or a text to start selecting. **Select all** then picks only what the search found (e.g. every OTP). Deleting them teaches junk.
- It looks at sender, sender brand (e.g. `AMAZON` in `VM-AMAZON-S`), short codes vs phone numbers, links, and words.

Day one it knows nothing: tick spam yourself and tap Go ahead, or just keep deleting spam in your normal messages app and open SMS Cleaner now and then.

## Deleting (important)
Android only lets the **default SMS app** delete texts. On Go ahead the app asks to become the default for a moment, deletes, then sends you to switch back.
- Deleted texts are **permanently** removed; there is no undo.
- Until you switch back, you won't get new-text notifications, and picture messages (MMS) can be lost. Switch back right away.
