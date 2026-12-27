# Freedive with Pip

Install [Freedive Control](ANDROID.md) on Android 12 or later. The first screen offers five steps. Choose a model, decide whether to enable phone control, review screen sharing and choose where to start. **Set up later** opens Freedive without connecting anything. Reopen the guide from Settings. There is no Freedive account. The model you choose may require its own account or key.

## See Pip in action

<p align="center">
  <img src="previews/chat.gif" width="31%" alt="In Chat, Qwen answers a question about why fireflies glow">
  <img src="previews/watch.gif" width="31%" alt="In Watch Pip, Pip previews a launch and opens Android Clock">
  <img src="previews/ask.gif" width="31%" alt="Over another app, a separate answer bubble moves while Ask Pip stays available">
</p>

From left to right, **Chat**, **Watch Pip** and the floating **Ask Pip** bar. The first two clips show the signed beta connected to a local Qwen3.5-4B server. The last uses simulated replies to show the answer animation. All three were captured on an Android 16 emulator.

## One conversation, three ways to work

| Mode | Where work happens | What you need |
| --- | --- | --- |
| Chat | Replies stay in Freedive. Pip stays in the conversation and cannot control apps in this mode. | A configured model |
| Watch Pip | Pip previews actions over the current app. You can also start from the floating Pip. | Android Accessibility for phone control. For multi-step work, choose **Screen text and controls** or **Screen text and screenshots** in **Settings → Screen sharing**. |
| Background | Pip opens another app on a selected secondary display. You can stay in chat or use another app. | Android 16+, one supported secondary display, Accessibility, a model, screen sharing and Quick navigation |

**Chat** works with the floating Pip hidden. Tap the menu to find a conversation, start a temporary one, manage skills or open Settings. Select **Appearance** to match your phone, use light surfaces or switch to dark. **Phone control** has the Accessibility shortcut and options for where and how Pip works. Apps are allowed by default. Select **Blocked apps** to exclude any of them. To approve every step, use **Navigation → Review each step**.

For tasks in apps, you can share visible text and controls with the chosen provider. Screenshots are a separate choice on Android 14+. Check the provider name before enabling either. Read [what goes to your model](custom-models.md). Android can restrict access to protected windows. A live call has its own consent and uses the main screen. End the call before switching displays.

Tap **See steps** for previews and elapsed time. A preview can be cancelled. It is not a record of completed actions. A receipt reports what Pip could recheck, including which control appeared after a tap. If a result is uncertain, inspect the app before trying again. Use Stop to abandon a request. Android can still complete an action it already accepted.

## Talk to Pip during a task

While Pip floats over another app, tap **Ask Pip…** to type or tap the microphone to speak. Tap Pip to open chat and options. Drag Pip out of the way, or hold Pip while idle to hide the bar. Tap again to bring it back.

During voice input, tap **Stop** to cancel or tap the transcript to switch to typing. Only the final transcript can start a task. In Chat, dictation adds words to the draft and waits for Send. While Pip works, the input stays available alongside Stop, Pause and previews. Replies have their own movable bubble.

Tap the field to write a correction. While you type, the planner can finish thinking. Pip holds the next foreground action. A visible preview may pause. Tap Pip to discard a draft, or use Send or Enter to replace the old request with a new one. You can dismiss a separate answer without losing your text. Stop cancels pending work. An action already accepted by Android may still take effect.

In Background, Pip can keep working while you write or dictate a draft in chat. Use Send to change direction or Stop to cancel.

Use **Menu → Live sessions** or the floating control panel’s options to review the separate microphone and screen-sharing choices. In a supported OpenAI Live call, an answer can stay on its own card after Pip finishes speaking. Closing that card keeps the call open. Tapping Pip to switch to typing ends the microphone and screen-sharing session. This uses [GPT-Live with client delegation](https://developers.openai.com/api/docs/guides/live-delegation). [ChatGPT Skydive](https://openai.com/index/meet-skydive/) is a separate desktop feature.

## Try a second display

Keep the phone awake and unlocked. Disconnect any TV or cast and use only one secondary display. Choose **Background** and select the named display each time you restart Freedive. Ask Pip to work in an app that is not already visible on your main screen. Pip stops if the display disappears or the app moves to the main screen unexpectedly.

Tap **Take over** to stop Pip and open the app here, or **Open here** after a result. Android decides whether to resume that task or start another instance. Check the app before continuing. Use **Stop** to end the request without moving the app. Choose **Watch Pip** for your next task on the main screen.

### Android’s floating preview

1. On Android 16 or later, tap **Background → Open Developer options**. Choose **Simulate secondary displays** and select a single 720p display. Return to Freedive and select it under **Background**. Leave USB debugging off.
2. Drag the floating preview to move it or pinch to resize it. [Android owns this display](https://source.android.com/docs/core/display/multi_display/testing-dev-environment). It stays visible even when Pip stops and can mirror your main screen when idle.
3. To remove it, tap **Close display** in chat after the task ends. During a task, use **Stop and close display** or the **×** beside **Take over**. In Developer options, tap **Simulate secondary displays → None**. To restore it, repeat step 1.

Some phones omit this setting. The Android 15 test device did not expose the secondary app to Accessibility. Use **Watch Pip** there. Android controls keyboard focus, and switching apps can interrupt playback.

### Independent emulator display for development

The **Control debug** build also accepts a second screen created by the Android Emulator on supported Android 16+ images. Use a disposable emulator with synthetic data. Set **Simulate secondary displays** to **None** first. In [Extended controls → Displays](https://developer.android.com/studio/run/emulator-extended-controls), add one secondary display and apply the changes. In Freedive, choose **Background → Use Emulator 2D Display**.

The host owns this screen. Some emulator configurations put both screens in one window. For a separate window, set `hw.multi_display_window=yes` in the stopped test device’s `config.ini` before a cold boot. On macOS, minimize **Display 1** with the yellow window control and restore it from the Dock. The workspace stays connected. After the task ends, restore the window before removing the extra screen from **Extended controls → Displays**. Removing a minimized screen crashed Android Emulator 37.3.10 once on macOS. Removing a display disconnects Pip and may close or move its apps.

For a repeatable check, install the debug app and test APKs on a dedicated English-language emulator with Accessibility enabled for Freedive. With the extra screen configured, run the following from the project root. Replace the example serial with your test emulator’s serial.

```sh
adb -s emulator-5620 shell am instrument -w -e controlVoice true -e pipDisplay true \
  -e class dev.freedive.PipDisplayJourneyTest \
  dev.freedive.control.test/androidx.test.runner.AndroidJUnitRunner
```

This checks switching workspaces, a delayed search, a real Clock tab change, handoff and a conflict on the main display. Model replies come from a local test fixture.

## History, skills and learning

Freedive keeps up to 60 recent conversations with up to 40 turns each in local app storage. Delete a conversation from the drawer. Use **Temporary chat** to keep a conversation out of saved history and learning. Only recent turns from the same active model session and mode can supply conversational context. Reopening old text does not rerun an action. Screen images are omitted from history.

Under **Skills & memory**, you can write, edit, disable or delete a skill. Give it a descriptive title and use those words in a task. Leave out private information. You can also teach Pip from its next Watch Pip task. Start within five minutes. Review the suggested instructions and save only what is useful. This learns from Pip’s verified steps, without recording a video of your activity.

**Learn routes** stores app versions, screen signatures and control identifiers locally. Two completed tasks must agree before a connection is suggested. A conflicting transition retires it. Pause or forget an app’s routes individually. **Use memory for tasks** separately permits sharing relevant suggestions with this session’s model. A temporary chat skips both. Clearing skills and routes leaves conversations intact. This is local memory and retrieval. It does not train model weights.

## How Pip gets from a goal to a result

When a dialog interrupts an uncommitted step in the main planner, Pip discards the pending decision and any remaining batch. It can reobserve a recognized panel from the same app or return to a known parent up to three times. A target that moves before contact requires a fresh decision. A previous screen reappearing does not prove that an edit was applied. A private field, ambiguous destination or uncertain action can still stop the task.

The [planner](../src/control/kotlin/dev/freedive/PipRun.kt) combines the user's request, compatible tools, an optional plan, current evidence and a short record of previous actions. It can choose a launch directly. When already in the named app, it can start with that screen. A request can propose up to seven [conditional follow-up steps](../src/control/kotlin/dev/freedive/PipRouteStep.kt). Each requires a fresh, unique target and passes the native preview and dispatch checks separately. On a mismatch, the remaining steps are dropped and the model sees a new observation. An uncertain dispatch is never treated as an invitation to repeat it.

A control can stay in place while an adjacent status changes. When Pip can tie that change to a single navigation button, it gives the model the previous and current values. The model may choose that button again after a fresh check. This path allows at most six presses. Unrelated animation, an unchanged status or an uncertain effect cannot justify another press. A status change alone cannot prove the task is complete.

Accessibility supplies controls, relationships and states. Where authorized, the current image and optional text recognition supplement them. The [change summary](../src/control/kotlin/dev/freedive/PipInterfaceDiff.kt) separates layout shifts, new controls and edits. It helps the model replan. Completion still needs current evidence. The [research notes](RESEARCH.md) describe the Mika adaptations and their limits.
