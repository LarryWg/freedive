# Run a model on your computer

You can run an open model on your own computer and connect Freedive to it over USB. You don't need an account or a key, and nobody charges you per request. Your goal and screen text go from the phone to your computer and stop there. After you download the model, neither device needs the internet.

A small model on a laptop is slower and makes more mistakes than a large hosted model. In our [speed tests](performance.md#earlier-typed-navigation-test), Qwen3.5-4B on an Apple M5 reached the right Clock tab in 24 of 24 trials with Control 0.4.0. On a CPU, Qwen3.5-2B opened Clock but stayed on the wrong tab, and Qwen3.5-4B timed out under heavy load. See [device results](device-testing.md#requests-and-interruptions-in-042).

## What you need

- A computer that can run one of the servers below.
- An Android 12+ phone with Freedive Control, a USB cable and [USB debugging](https://developer.android.com/studio/debug/dev-options) turned on.
- `adb` from [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools). Run `adb devices` and check that your phone is listed.

## Choose a runtime

All three serve an OpenAI-compatible API that Freedive can use.

| Runtime | Install | Port | In Freedive |
| --- | --- | --- | --- |
| [Ollama](https://ollama.com/download) | App for macOS, Windows and Linux | 11434 | **Ollama** |
| [LM Studio](https://lmstudio.ai/download) | App for macOS, Windows and Linux | 1234 | **LM Studio** |
| [llama.cpp](https://github.com/ggml-org/llama.cpp#quick-start) | Installer, release binaries or source | 8080 in this guide | **Custom server** |

The **Ollama** and **LM Studio** choices in Freedive use fixed addresses: `http://127.0.0.1:11434/v1` and `http://127.0.0.1:1234/v1`. If your server uses another port, choose **Custom server** and enter the address yourself.

Recent llama.cpp builds use a different default port, so pass `--port 8080` every time.

## Choose a model

Freedive needs a model that:

- replies with one strict JSON object and nothing else,
- has enough context for the goal, the visible screen and the instructions,
- accepts images, if you plan to select **Screen text and screenshots**.

Freedive does not ask the server for a JSON mode. The model has to follow the instructions on its own. Thinking text in the reply also breaks the JSON, so use a model without thinking or turn thinking off.

| Model | Ollama name | Images | Notes |
| --- | --- | --- | --- |
| Qwen3.5-4B | `qwen3.5:4b` | Yes | The only model on this list we have tested. The [speed tests](performance.md#what-we-measured) used [Q4_K_M](https://huggingface.co/unsloth/Qwen3.5-4B-GGUF) on llama.cpp with reasoning off. |
| Qwen3 4B Instruct 2507 | `qwen3:4b-instruct` | No | [Non-thinking only](https://huggingface.co/Qwen/Qwen3-4B-Instruct-2507). A good fit for Ollama, which may ignore **Disable thinking**. |
| Qwen3.5-9B | `qwen3.5:9b` | Yes | Larger and slower. Try it if 4B makes mistakes and your computer has the memory. |
| Gemma 3 4B | `gemma3:4b` | Yes | [128K context](https://ollama.com/library/gemma3). Not tested with Freedive. |
| Gemma 4 E2B or E4B | `gemma4:e2b`, `gemma4:e4b` | Yes | [Configurable thinking](https://ollama.com/library/gemma4). Not tested with Freedive. |

Download sizes are on each model's page in the [Ollama library](https://ollama.com/library). In LM Studio, search for the same model names. For llama.cpp, use a GGUF file from Hugging Face.

Start with a 4B model. Move up only if it fails your tasks.

## Connect over USB

Over USB, `adb reverse` maps a port on the phone to the same port on your computer. Freedive connects to `127.0.0.1` on the phone and reaches the server on your computer. Freedive allows plain HTTP only for this address and only without a key, so leave API keys off the server.

Every runtime follows the same steps:

1. Start the server on your computer and load a model.
2. Run `adb reverse tcp:<port> tcp:<port>`.
3. Open **Freedive → Choose a model** and expand **Connect a server**.
4. Pick the runtime, tap **List available models** and choose a model.
5. Tap **Use for this session**.
6. Try a small request, such as *“What’s a lap time?”*. To let the model read the screen, select **Settings → Screen sharing → Screen text and controls**.

If you unplug the phone or restart `adb`, run `adb reverse` again. To remove the mapping when you're done, run `adb reverse --remove tcp:<port>`.

### Ollama

```sh
ollama pull qwen3:4b-instruct
ollama run qwen3:4b-instruct "Say hi"
adb reverse tcp:11434 tcp:11434
```

The Ollama app runs the server in the background. Without the app, start it with `ollama serve`. The `ollama run` line loads the model so your first request doesn't wait for it. Ollama keeps a model loaded for [5 minutes](https://docs.ollama.com/faq) after its last request. Set `OLLAMA_KEEP_ALIVE` to change that.

For longer screens, raise the context length when you start the server. Our speed tests used 8,192 tokens. Quit the Ollama app first, since it already uses the port.

```sh
OLLAMA_CONTEXT_LENGTH=8192 ollama serve
```

In Freedive, choose **Connect a server → Ollama**.

### LM Studio

1. Download a model in LM Studio and load it.
2. Open the **Developer** tab and turn on **Start server**. You can also run `lms server start --port 1234`. Without `--port`, LM Studio uses the [last port](https://lmstudio.ai/docs/cli/serve/server-start) you chose.
3. Run `adb reverse tcp:1234 tcp:1234`.

In Freedive, choose **Connect a server → LM Studio**.

### llama.cpp

This is the setup from our [speed tests](performance.md#repeat-the-run).

```sh
llama-server --model Qwen3.5-4B-Q4_K_M.gguf --alias Qwen3.5-4B \
  --host 127.0.0.1 --port 8080 --reasoning off -c 8192
adb reverse tcp:8080 tcp:8080
```

To download the model from Hugging Face instead of a local file, replace `--model …` with `-hf unsloth/Qwen3.5-4B-GGUF:Q4_K_M`. For images, the server also needs the model's projector file. `-hf` downloads it when the repository has one. Otherwise pass `--mmproj`. See the [server options](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md).

In Freedive, choose **Connect a server → Custom server** and enter `http://127.0.0.1:8080/v1`. The model ID is the `--alias` value.

### Turn off thinking

On the model page in Freedive, tap **More options** and turn on **Disable thinking**. Freedive then sends `chat_template_kwargs: {"enable_thinking": false}` with each request.

| Runtime | What works |
| --- | --- |
| llama.cpp | Start with `--reasoning off`. The server also [accepts](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md#post-v1chatcompletions-openai-compatible-chat-completions-api) the switch per request. |
| LM Studio | Turn on the switch. If replies still contain reasoning, use the model's thinking setting in LM Studio if it has one, or pick a model without thinking. |
| Ollama | Ollama has its [own thinking controls](https://docs.ollama.com/capabilities/thinking), which Freedive does not send. Pick a model without thinking, such as `qwen3:4b-instruct`. |

If the server returns an error when the switch is on, turn it off.

## Over Wi-Fi

Freedive refuses plain HTTP to any address except `127.0.0.1`. An address such as `http://192.168.1.20:11434/v1` will not connect. This is on purpose. Your goal and screen text would cross the network unencrypted.

You have two options:

- **Keep USB.** `adb reverse` works the same with any runtime.
- **Use HTTPS.** Put the server behind a reverse proxy with a certificate from a public certificate authority, for a domain name you control. Choose **Custom server** and enter `https://<your domain>/v1`. Freedive keeps Android's [default trust settings](https://developer.android.com/privacy-and-security/security-config), which accept only system certificates. A self-signed certificate or one you install on the phone won't work. Require an API key on the server and enter it in Freedive's key field.

Don't open the server to your whole network without a key. Ollama, LM Studio and llama.cpp all listen only on `127.0.0.1` by default.

## Troubleshooting

| Problem | What to check |
| --- | --- |
| **List available models** finds nothing | The server is running and a model is downloaded or loaded. `adb reverse` uses the same port as the server. Run it again after you reconnect the cable. |
| *Could not reach the model* | The same checks. On your computer, run `curl http://127.0.0.1:8080/v1/models` with your port. It should list your model. |
| *The server declined the request* | A 404 usually means a wrong path or port. The base URL must end in `/v1` and point at the model server. Check the model ID too. |
| *Check the key and server address* | Custom addresses must end in `/v1`. HTTP works only on `127.0.0.1` with the key field empty. |
| *The provider rejected the API key* | Over USB, start the server without an API key. Freedive doesn't accept a key with plain HTTP. |
| *The model timed out* | The server loads the model on the first request. Load it before you start, as shown above. The model list and short requests stop after 30 seconds. |
| *The reply was not a supported plan* | The model added text around the JSON or wrote an action Freedive doesn't support. Turn off thinking or try a larger model. |
| *This request is too large* or *The reply was cut short* | Raise the context length with `OLLAMA_CONTEXT_LENGTH`, `-c` for llama.cpp, or the context setting when you load a model in LM Studio. Thinking also uses output tokens. See [Turn off thinking](#turn-off-thinking). |
| Screenshots don't help | Select **Screen text and screenshots** only for a model that accepts images. For llama.cpp, load the projector file. |

## Measure your setup

To compare models on your own computer, follow [Test with your own model](device-testing.md#test-with-your-own-model) and [Repeat the run](performance.md#repeat-the-run). Both use a disposable phone with synthetic data. Our results for Qwen3.5-4B are in [speed tests](performance.md#earlier-typed-navigation-test).

For every connection option, see [Choose a model](custom-models.md#connect-a-server). The address rules are in the [connection code](../src/control/kotlin/dev/freedive/PlannerClient.kt).
