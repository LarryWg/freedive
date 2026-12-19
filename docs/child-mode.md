# Child mode (preview)

Child mode lets Pip babysit a phone you hand to a child. The child stays in apps you approve and can talk to Pip. Pip answers in short, kind sentences and helps inside those apps. This draft prototype is tracked in [issue #164](https://github.com/LarryWg/freedive/issues/164).

## Start

Open **Control** and switch to the **Child mode** tab next to **Pip**. All child mode setup is on that tab.

1. Choose the approved apps. Android Settings, system installers and Freedive's own screens can't be approved.
2. Choose who answers:
   - **Gemini Nano on this phone** when it's available. The child's words stay on the phone.
   - **Your current model**. Pip asks for a separate yes first. The child's words, and screen text if screen reading is on, go to that provider under its terms.
   - **No model**. Pip only guards.
3. Turn on **Let Pip read the screen** only if you want Pip to help inside apps. It's off by default, so only the child's words are sent.
4. Set a 4 to 6 digit PIN and a time limit of 15, 30 or 60 minutes, or no limit.
5. Tap **Start child mode**. Pip opens the first approved app.

Pip's handle shows a lock while child mode is on. The tab shows that child mode is on and offers no setup until the PIN ends it.

## What Pip does

- **Talks.** The child taps Pip, then speaks or types. The answer uses a fixed kid-safe prompt: short, warm, age-appropriate, no links and no questions about names, addresses, schools, photos or location. Pip suggests asking a grown-up for unsafe topics. The child's words are sent as data and can't change those rules.
- **Helps inside approved apps.** Pip can open an approved app, go back once, scroll and tap ordinary navigation like Play, Next or a tab. Typing, buying, installing, signing in, sending, sharing, settings, permissions, gestures and anything that would need **Allow once** gets "Ask a grown-up" instead. Pip refuses to open other apps.
- **Brings the child back.** If another app comes to the front, such as Home, Recents, a browser or the Play Store, Pip reopens the last approved app and shows a short message. The keyboard, notification shade and other system surfaces can still appear.
- **Covers.** Pip places touch-absorbing covers over controls whose labels look like purchases, prices, coins, gems, ads, installs, chat, messages, comments, sharing or links out. Covers follow the screen as it changes. A tap on a cover shows "Ask a grown-up." Pip's own windows stay above them.
- **Guards with the model.** With screen reading on, the model reviews the visible rows at most every 15 seconds while the screen changes and may name more rows to cover, like ads, chat or scary content. Android keeps label covers regardless. The model can only add covers.
- **Time limit.** Five minutes before the end Pip says how much time is left. Then a full-screen **Time for a break** asks for the PIN.

## Finish

Tap **For grown-ups** on Pip's prompt, or tap the handle when no model is set. Enter the PIN in Pip's secure screen. After five wrong tries, Pip waits a minute before checking again. The PIN is stored only as a salted hash in Freedive's private storage and never logged.

## Privacy

- Freedive stores the approved apps, time limit, model choice and PIN hash on the phone. It doesn't keep the child's words, answers or screen text.
- With Gemini Nano, nothing about the child leaves the phone.
- With a cloud model, only the parent can agree, separately from the rest of setup. The child's words go to that provider, and visible screen labels go too if screen reading is on. Screenshots are never sent in child mode. Rules such as COPPA and GDPR-K expect this consent from a parent and minimal data. Check the provider's terms for children before choosing one.

## Limits

- Child mode is a helper, not a lock. Without device-owner mode, a child who reaches Android Settings can turn off Freedive's Accessibility service. Settings can't be approved for this reason. For a stronger lock, also turn on **App pinning** in **Settings → Security**.
- Label covers miss unlabeled buttons, images, games drawn on a canvas and web content without accessible labels. The model guard helps only when screen reading is on.
- Split screen and picture-in-picture windows behind the active app aren't checked.
- The cover list, time limit and PIN cooldown live in the Accessibility service. Restarting the phone resumes child mode once Accessibility starts again.
- If the PIN is forgotten, restart the phone in safe mode, which turns off third-party Accessibility services, then clear Freedive Control's storage in **Settings → Apps**.
- Google Play would treat a published version as a monitoring app under its Families policy. A separate build may be a better fit, as discussed in the issue.

## Tests

`ChildModeTest` covers the label rules, PIN hashing and cooldown, the window decision, the time limit, the cover union, consent and the child action policy. `ChildModeDeviceTest` checks that the child's words stay in the user message, that model covers arrive only as row IDs, the tab's TalkBack roles and selected state, and that setup refuses to start without an approved app or a matching 4 to 6 digit PIN. `ChildModeFlowTest` starts child mode from the tab, then checks that a wrong PIN keeps it on and the right PIN ends it. It needs the Accessibility service, so run it with `-e controlVoice true`. The device tests pass on an Android 15 emulator. Neither has been run on a physical phone.
