# SMS Cleaner (Android)

A texting app (conversations, chat view, send/receive, notifications, contact names) with a self-learning cleanup built in. Runs on your phone: your texts never leave it, and the internet is used only to update the app. Learns which texts you delete, puts look-alike texts in a cleanup bucket, and deletes them only when you tap **Go ahead**.

- Tap **Make SMS Cleaner your messages app** once; Android requires that for sending, receiving and deleting.
- Long-press a conversation or a text to delete it; received texts you delete are learned as junk.
- New texts that look like junk arrive with a silent notification.
- Three tabs: **Chats**, **Highlights** and **Clean up** (its badge shows how many texts look like junk). Chats can be filtered to Unread, People or Businesses.
- One-time codes, bank/card/UPI payments, bills, orders and trips are shown as cards instead of long texts; tap a card for the original wording. **Highlights** collects them from every chat, with money spent and received per month.
- Not supported: picture/group messages (MMS) and RCS chat. While this is your messages app, MMS are not received.

## Install
APK: `app/build/outputs/apk/debug/app-debug.apk` (Android 10+).
- USB: enable Developer options → USB debugging, then `adb install app/build/outputs/apk/debug/app-debug.apk`
- Or copy the APK to the phone and open it (allow "Install unknown apps").

Rebuild: `.\gradlew.bat testDebugUnitTest assembleDebug`

## How texts become cards
`SmsParser.kt` matches the wording Indian banks, couriers, billers and IRCTC/airlines commonly use; nothing leaves the phone. If it isn't sure, you see the ordinary text. Only business senders get cards (an ordinary phone number can only produce a one-time code), and promotional senders (`-P`) don't. Monthly totals add up what the texts say: payments your bank didn't text about are missing, failed payments and credit card bill payments received are left out, and a payment reported twice with the same reference counts once. To support a new wording, add a sample to `SmsParserTest.kt` and adjust the pattern.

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

## Updates
Every merge to `main` is published as a [release](https://github.com/notashock/sms-cleaner/releases/latest), and the app updates itself from there.
- It checks when you open it and about twice a day in the background. The first time, tap **Update** on the home screen and allow installs from SMS Cleaner.
- After that, on Android 12+ new versions install by themselves while the app is closed, and a notification tells you. If your phone still wants a confirmation (Android 10 and 11 always do), you get a notification and tap **Update**.
- To stop automatic installs, turn off SMS Cleaner under Settings → Install unknown apps.
- Builds made on a PC (version 1.0.1) don't check for updates.
