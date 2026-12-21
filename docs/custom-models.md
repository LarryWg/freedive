# Choose a model

Open **Freedive → Choose a model**. Tap the current model name to change it. Every selection starts with just your request. To let Pip read the screen, turn on **Settings → Agent mode** for that session.

| What you have | Where to tap |
| --- | --- |
| An eligible ChatGPT account | **Continue with ChatGPT**. Allow plan usage on the provider’s page. |
| OpenRouter credits | **Continue with OpenRouter**. Review key expiry and spending limits. |
| A supported phone with Gemini Nano ready | **Gemini Nano**. The app checks availability through Android. |
| A provider API key | **Use an API key**. Choose OpenAI, Anthropic, Gemini, OpenRouter or DeepSeek. |
| Your own model server | **Connect a server**. Choose Ollama, LM Studio, [a computer on your network](#pair-a-computer-on-your-network) or a custom OpenAI-compatible address. |

## Plan while listening

With ChatGPT sign-in, enable **Agent mode** and **Quick navigation**, then switch on **Plan while listening** in Settings. It starts off. Turning off either prerequisite or choosing a new model resets it.

After a partial transcript stays unchanged for 240 ms, Pip can send it to ChatGPT to prepare one response. This can happen for any kind of request. The prediction includes no audio, screen content or app inventory. It can count toward usage even if you change your mind.

Pip waits for the final transcript, checks the destination and rechecks the active screen before acting. A correction discards the prepared action. You can also leave this setting off and speak normally.

For “Open Clock then show me the stopwatch”, the model can propose Clock and Stopwatch together. Pip checks the final words, previews the launch and checks the destination. It then verifies the visible control before using it. A late prediction cannot start a launch by itself.

## Live sessions

In Freedive Control, go to **Settings → Live sessions**. Choose the connection that matches your account.

**GPT-Live 1.2 in Pip**

1. Choose a regular OpenAI chat model with your own OpenAI API key. That model plans phone actions. The same key needs access to [GPT-Live 1.2](https://developers.openai.com/api/docs/models/gpt-live-1.2). OpenAI bills the call and the action model separately.
2. Enable Freedive Control in Accessibility and turn on **Agent mode**. Return to **Live sessions**, tap **Share entire screen and mic**, grant microphone access and review Android’s full-screen sharing request. Keep sensitive apps and notifications out of view.
3. Ask a question about the screen or tell Pip to do something. For example, ask it to point to a visible control. Tap **Stop** on Pip to end the call. You can also end it in Settings or from the notification if visible.

The [WebRTC connection](https://developers.openai.com/api/docs/guides/voice-webrtc/) sends continuous microphone audio and screen video to OpenAI, including while Pip acts. Android protects secure surfaces. Video can contain private details even when **Share screenshots** is off. That switch separately controls still images for the action planner. Pip asks Android for the entire display so you can switch apps during the call.

GPT-Live speaks directly. For [delegated tasks](https://developers.openai.com/api/docs/guides/live-delegation/), Pip matches recent speech to the active window and asks the selected chat model for actions using the normal review and target checks. Speech transcripts can be incomplete or wrong. New speech interrupts an active task. Pip ends sharing after ten minutes, when the screen locks, when permissions or the model change, or when handing over a drawing or draft. Each new call requires fresh screen consent.

**Skydive via Joyride**

This opens [Joyride](https://github.com/fundotinc/joyride), an experimental third-party Android app, or its GitHub page if missing. Sign in there with an account that has Skydive access. Joyride manages its own accessibility permissions, media sharing and Stop control. Freedive passes no account, key, prompt or screen data to Joyride. [ChatGPT plan sign-in](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) in Freedive supports text and images only for these tasks.

## Live mode

1. Choose **Use an API key → OpenAI** and select a supported `gpt-realtime` model. For your own [Realtime WebSocket server](https://developers.openai.com/api/docs/guides/realtime-websocket/), choose **Connect a server → Custom** and enter `realtime/<model ID>`. The server must implement [Realtime conversation events](https://developers.openai.com/api/docs/guides/realtime-conversations/). An ordinary Chat Completions endpoint alone cannot accept this connection.
2. With Accessibility connected, enable **Settings → Agent mode → Live mode**. Enable **Share screenshots** separately if you want to include images. Live mode starts off for every new model selection. ChatGPT sign-in uses a different connection and does not enable this switch.
3. Opening Pip connects to the provider. Sharing begins when you tap the mic or submit typed text. Android recognizes speech on the phone. Pip sends changing transcripts and visible screen text to the same session while you speak. With images enabled, Pip also samples the eligible active window and sends changed thumbnails. It skips private windows and excludes its own overlay.
4. Pause or tap Stop to disconnect. Resume starts a new connection and checks the screen again. Closing the panel, replacing the model or finishing the task also ends the stream.

With Quick navigation, Pip can prepare a model response during a pause in speech. The final transcript must match the prepared request exactly. Live screen updates remain separate from this first prediction.

Partial transcripts, screen updates and discarded predictions can incur provider charges. Use a test screen without private information.

When Pip recognizes a request to draft an email, it disconnects Live mode for the rest of that utterance and finishes listening on the phone. The provider may already have received screen text, optional images and earlier partial transcripts. Pip sends the final draft request separately with only your words and drafting instructions. To avoid sharing screen content, type the request or turn off Live mode before speaking.

## Sign in through your browser

1. Choose an account. The system browser opens the provider’s site. Freedive briefly listens on this phone for the sign-in response. You can cancel in Freedive.
2. Return to the picker, load the provider’s models and select one. Cancelling or failing to load the list leaves an existing selection in place. Availability and usage limits depend on your account.
3. Ask for a small task. Try `Search for shoebills`. Pip shows the model’s name with each step. Check the result in the receiving app.
4. Reopen the model page to manage usage, sign out or switch. A new session requires fresh consent for screen sharing.

[ChatGPT sign-in](https://developers.openai.com/siwc/token-sharing-open-source/sign-in) uses the Responses API. Freedive asks for plan access and sets `store` to `false`. It saves an installation ID, a public client ID and a hash of the account ID for future sign-ins. Tokens stay in memory. Signing out asks the provider to revoke access. Use **Use another ChatGPT account** to register a different account.

[OpenRouter sign-in](https://openrouter.ai/docs/guides/overview/auth/oauth) creates a key for Freedive. The browser flow requests a one-hour key by default. Signing out removes it from Freedive. Manage or revoke the key with OpenRouter.

## Connect a server

A custom server needs a base URL ending in `/v1` and a model ID. Use HTTPS for remote connections. Enter a bearer key only in the key field. The only HTTP exception is a keyless server on `127.0.0.1`. That address refers to the phone itself. To run a free model on your computer, see [Run a model on your computer](local-models.md). For automated checks against your own server, see [USB testing](device-testing.md#test-with-your-own-model).

The picker uses `GET /models` under the base URL. Choose a model that returns strict JSON and has enough context for the target screen. Enable images only for a model that accepts them.

[Gemini Nano](https://developers.google.com/ml-kit/genai/prompt/android/get-started) uses Android’s model through ML Kit. Availability depends on the phone. It uses a shorter prompt and text controls. If the phone supports the model but has not downloaded it, the picker shows **Download Gemini Nano**. The download starts only after you tap it. If Android reports that it is unavailable, the picker explains the status.

### Pair a computer on your network

To use a model server on a computer on the same Wi-Fi or Tailscale network, run the pairing script from this repository on that computer. It needs Python 3.9 or later and the `openssl` command, which comes with macOS, most Linux systems and Git for Windows.

```sh
python3 tools/pair.py --upstream http://127.0.0.1:11434
```

Use your server’s address for `--upstream`, for example `http://127.0.0.1:1234` for LM Studio. The script creates a self-signed certificate in `~/.freedive-pair`, starts an HTTPS proxy on port 8443 and prints a pairing code and QR code. In Freedive, choose **Connect a server → Computer on your network**, then tap **Scan QR code** or paste the code. List the models and pick one.

- The code holds the computer’s address, port, certificate fingerprint and a new random token. Keep it private, and don’t send it through a chat or email service.
- Freedive accepts only private addresses: `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16` and `100.64.0.0/10`. If the script picks the wrong one, pass `--host`.
- Freedive trusts only the paired certificate, for that address only. If the certificate changes, it stops before sending anything and asks you to pair again.
- The proxy forwards only `GET /v1/models` and `POST /v1/chat/completions`, and only with the token. Stopping the script ends the pairing. The code stays in Freedive’s memory until Android ends the app. Freedive doesn't remember a paired computer between sessions, so scan the code again after a restart.
- Plain HTTP to another computer is still refused.
- Scanning uses Google Play services, needs no camera permission and returns only the text. Google may collect usage data. To avoid this, paste the code.

On an emulator, run `python3 tools/pair.py --host 10.0.2.2 --bind 127.0.0.1`.

## Sessions and streaming

Pip connects directly to the selected provider. A [session](../src/control/kotlin/dev/freedive/ModelTransport.kt) reuses HTTP connections or the phone model client across requests. Idle connections may close. Switching models, forgetting a connection or signing out cancels requests on the old session. Sign-in tokens and screen consent expire when Android ends the app process. Freedive remembers the selection. On the next start, a keyless server, an available Gemini Nano or a remembered key reconnects. Other providers fill in the model and ask for the key or a new sign-in. Agent mode starts off.

Standard server connections request a stream from `POST /chat/completions`. A compatible server can return server-sent events (`text/event-stream`) or one complete JSON response to the same request. ChatGPT sign-in uses a Responses stream at `POST /responses`. A connection failure never switches providers.

Pip validates a complete model action before using it. While the reply streams, Pip can show a [drawing preview](control-commands.md#drawing) or [open an app you explicitly named](#plan-while-listening). **Stop** cancels the active request and discards late replies. It cannot recall data already sent.

## Reasoning

| Connection | What Pip requests for agent turns |
| --- | --- |
| ChatGPT sign-in | Pip prefers `none`, then `minimal`, then `low` among the levels listed by the model. |
| OpenAI Chat Completions | `none`, `minimal` or `low` based on the [model ID](../src/control/kotlin/dev/freedive/PlannerJson.kt). |
| OpenAI Realtime | Pip requests minimal reasoning on [supported models](../src/control/kotlin/dev/freedive/RealtimeChannel.kt) for every turn. |
| [Gemini API](https://ai.google.dev/gemini-api/docs/openai) | `none` for 2.5 Flash, `minimal` or `low` on other supported models. |
| [DeepSeek](https://api-docs.deepseek.com/guides/thinking_mode) | Thinking disabled for Flash and V4 Pro. |
| Gemini Nano | Thinking disabled through ML Kit. |
| Ollama, LM Studio or custom server | **Disable thinking** sends `chat_template_kwargs.enable_thinking=false`. Leave it off if the server rejects this option. |

Other connections and unrecognized model IDs use provider defaults. Models can ignore unsupported settings. Less reasoning may affect accuracy on complex tasks.

## What your model receives

- [GPT-Live sessions](#live-sessions) send screen video and microphone audio throughout the call. The following settings describe individual model requests.

- For [email drafts](control-commands.md#draft-an-email), the drafting request contains only your goal and drafting instructions. See [Plan while listening](#plan-while-listening) and [Live mode](#live-mode) for what may already have been shared while listening. The model cannot choose a recipient or send the email. Copying or opening the draft in a mail app takes a separate tap.
- With **Agent mode** off, Pip can answer a general question, draw, search publicly or open a destination using your goal alone. The receiving app still gets its own search or launch request.
- Pip normally sends your words first. The model can respond directly, propose an action or ask to inspect the screen. **Live mode** can include the current screen with the first decision and stream updates while you speak or Pip works.
- A follow-up from an answer card includes only the previous exchange as conversation context. It cannot grant permission for another action. Closing the card, changing models or leaving the app clears this context. Private draft requests exclude it.
- With **Agent mode** on, a screen request can include visible labels and their action types, the current app name, apps mentioned in the goal and recent results. Filled editor values are omitted from the text list. Visible text elsewhere can still contain private information.
- For an explicit launch or a tab in a named app, such as *“Show me the Saved tab in Sketch Pad”*, Pip can request the launch without sending rows, images or history from the previous app. The model still chooses whether to open the named app. Pip checks the new screen before taking another step.
- **Share screenshots** samples the active app on Android 14+ during a task. A request-based model receives a checked image with a screen observation. A Realtime session with **Live mode** enabled can receive changing frames as the task runs. Android can deny capture. Pip omits the image when its checks fail. Text filtering cannot remove every private detail from an image.
- **Remember key on this phone** is on by default. The key is encrypted with an Android Keystore key and stored in app storage excluded from backup and device transfer. Freedive reuses it only for the provider and server address it was entered for. Changing the address clears the key field. If the key cannot be unlocked, Freedive deletes it and asks for it again. Turn the option off or use **Forget model** to delete it.
- Sign-in tokens stay in memory and are never saved. Freedive saves the provider, model ID, custom server address, thinking or reasoning option and cost rates in the same storage. **Forget model** or **Sign out** clears them. A provider can retain requests according to its own terms.

## Cost and limits

A single task can make several requests. Check your provider’s usage page for charges. Optional input and output rates use US dollars per million tokens. At $0.50 for input and $2 for output, 1,000 input tokens and 250 output tokens cost about $0.001. Blank rates mean the price is unknown.

For Chat Completions, Pip allows 512 output tokens for a one-time plan, 1,024 for the standalone prompt and 4,096 for an agent turn with drawing available. The model can finish earlier. ChatGPT sign-in uses provider limits. The phone model limits a drawing-capable response to 1,536 tokens or less to fit its context. Pip discards truncated actions.

## Implementation

Each agent turn returns one [action object](../src/control/kotlin/dev/freedive/AgentAction.kt). For example, `{"answer":"This setting silences notifications.","anchor":3}` asks Pip to show an answer near row 3. The optional anchor must identify a visible row on the current screen. Android chooses the card position locally.

When the model needs phone context, it can return `{"inspect":true}` on a message-only turn. This requires Agent mode. Pip checks the foreground window and sends a fresh observation in a separate request. A reply cannot authorize a tap or mark a task complete.

For actions in another app, Android rechecks the target and observes the outcome before the next request. A model can return `{"select":4}` to tap a final tab. If the request ends at that tab, Android can finish locally after verifying that the same control became selected. A request to do something on that tab still needs evidence of the action.

Pip listens to screen changes during the task. New content can trigger an earlier check. If focus changes or an edit invalidates a target, Pip stops. **Pause** and **Stop** both turn off observation.

The separate manual **Ask model** preview uses the [plan parser](../src/control/kotlin/dev/freedive/PlannerJson.kt) and shares an optional list of selected labels once.

[Connection code](../src/control/kotlin/dev/freedive/PlannerClient.kt) · [Account handling](../src/control/kotlin/dev/freedive/ProviderLogin.kt) · [Device checks](device-testing.md)
