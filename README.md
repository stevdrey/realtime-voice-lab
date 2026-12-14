# Realtime Voice Lab

A small JavaFX desktop playground for learning OpenAI Realtime API directly from the JVM.

**Status:** Connect and Disconnect manage a GA Realtime session. Typed messages receive streaming text replies. Hold the microphone to record a voice turn and release it to hear a streamed reply with an assistant transcript. To display approximate microphone transcripts, select an input transcription model before connecting. Transcription of microphone input is off by default. See [RVL-005](../../issues/11).

The Event Inspector shows the latest 256 Realtime events in memory. Filter by type, direction or event ID (shown in the row tooltip and JSON), then select a row and expand **Redacted JSON**. Audio chunks show their decoded byte counts. See [RVL-006](../../issues/12).

Open **Settings** to choose a model, voice and mode or edit instructions from the Free Conversation and English Coach presets. In Text mode, the microphone is disabled. Typed messages receive text replies in both modes. See [RVL-007](../../issues/13).

In Audio mode, **Turn detection** offers **Push to talk**, **Server VAD** and **Semantic VAD**. Push to talk is the default. In either VAD mode, click the microphone to start a listening window of up to 30 seconds. Speaking during an assistant reply interrupts playback. The input and output work best with headphones. See [RVL-008](../../issues/14).

The default **Demo counter** tool preset offers a local calculation in text and audio turns. Ask it to use the demo counter with a current value of 40 and a change of 2. It calculates the next value without changing the workspace. See [RVL-009](../../issues/15).

To try voice control, select **Toy workspace and themes** under **Settings → Tool preset** before connecting. Ask to change the swatch to green, switch the toy panel to midnight, and add 3 to the counter. The panel shows each setting and supports a reset to indigo, slate, and 0. See [RVL-010](../../issues/16).

The footer shows the latest voice response latency, elapsed session time and estimated Realtime response cost in USD. Hover over **Est. cost** for usage, pricing date, rate limits and exclusions. Input transcription is billed separately. A local pricing file and an optional estimated spend cutoff are documented in [Security and cost](docs/wiki/Security-and-Cost.md). See [RVL-012](../../issues/18).

Use **Settings → Role** to select **Free Conversation**, **English Coach**, **Restricted Interviewer**, or **Comic Creator Coach**. If connected, confirm with **Switch and disconnect**. The app stops the current turn and clears its conversation, draft and toy workspace. Start a fresh session with the selected role and its permitted tools. See [RVL-023](../../issues/56).

While disconnected, open **Memory**, select a numbered local profile and optional project, then choose **Open**. Each combination starts with memory off for the selected role. Choose **Enable…** to store reviewed fictional notes. Comic Creator requires **Parent access…** and explicit parental opt-in. Use **Search** to rank notes by local word hashes. Different words can match. **Browse all** lists the selected kind in pages of 25, including unindexed notes. **Revoke…** deletes all kinds in that scope. Notes expire after 30 days and are readable on disk in `~/.realtime-voice-lab/memory.db`. The explorer never captures conversations or sends notes to the model. See [RVL-029 verification and limits](docs/wiki/Testing.md#rvl-029-memory-explorer).

Select **Restricted Interviewer** to practice a software engineering interview in text with tools disabled. After connecting, type `start`, then use `answer:` or `clarify:` followed by your message. The app redirects messages outside those forms locally. See [RVL-013 and its test scenarios](docs/wiki/Testing.md#rvl-013-restricted-interviewer-verification).

Select **Comic Creator Coach**, then choose **Start story** on the session button. Pick a story level for ages 5–8 or 9–12 and answer five short questions with fictional ideas. The guide runs locally in text and adds each accepted idea to the conversation and storyboard. See [RVL-024](../../issues/57).

After the outline is complete, use **Add** or select a row and choose **Edit item** to revise, move, or remove it. Select a scene to add a panel, or select a panel and choose a fictional speaker to add dialogue. **Undo** restores up to 20 recent revisions. **End story session** clears the storyboard and revisions from the workspace. See [RVL-025](../../issues/58).

Use **Projects** in Comic Creator Coach to save the current storyboard under a made-up name, open it for editing later, or delete a saved copy. Projects are stored locally under `~/.realtime-voice-lab/stories/`. **Export printable PDF…** creates US Letter sheets with scene and action text, dialogue, and blank panels for drawing. Save and export use the story items already shown in the storyboard. See [RVL-026](../../issues/59).

To enable Laya for Comic Creator, put `laya-multilingual.int8.onnx` and `tokenizer.json` from the [pinned Apache-2.0 model bundle](https://huggingface.co/Perfica-Dev/laya-multilingual-base-onnx/tree/128871e7d3167d4d091af0cbfa7ed62e17433d0a) in a local directory. The files are about 397 MiB together. For a checkout using the ignored `.rvl-models/laya` directory, launch with:

```sh
RVL_COMIC_LAYA_MODEL_DIR="$PWD/.rvl-models/laya" ./gradlew --offline run
```

The application verifies the files before local inference. Comic Creator preserves the surrounding story when it can replace an individual detail. It asks for a made-up replacement when an unclear detail is the entire answer. The role uses its built-in pattern checks when the model directory is unset.

Comic Creator is a local experiment for hands-on exploration with synthetic stories. Its privacy filter combines deterministic checks with optional local Laya inference. See the [tested behavior and research limits](docs/wiki/Testing.md#comic-creator-privacy-experiment) before trying new cases.

Open **Theme** in the app header to apply **Ocean**, save the current appearance under a name, or load a saved profile. Dismiss the dialog with **Close** or **Esc**. **Reset to default** restores the built-in indigo theme and keeps your saved profiles. Saving an existing name updates that profile. Profiles are case-insensitive and stored as versioned JSON under `~/.realtime-voice-lab/themes/`. The app starts with the default theme and you can load any saved profile after restart. Theme changes work during an active session. While VAD is capturing, the dialog offers **Stop listening**.

With **Toy workspace and themes** selected, ask for the current app theme or ask to preview **Ocean**. The app shows the preview and the header button changes to **Theme preview**. Open it to **Keep preview** or **Discard preview**. Closing the dialog also discards the preview. You can ask to apply a built-in theme directly, and **Undo theme change** restores the prior appearance after you apply or keep a tool-suggested theme. Save through the Theme dialog to retain an applied appearance as a profile. See [RVL-018](../../issues/51).

Use **Layout** in the header to put the conversation on the right, enlarge the message field, or hide the toy workspace. Clear **Hide toy workspace** to show it when the **Toy workspace and themes** preset is selected. Layout choices apply to the current window and can be changed during a session. See [RVL-020](../../issues/53).

Use **Show turn count** and **Show transcription status** under **Layout** to add or remove read-only widgets. With **Toy workspace and themes** enabled, you can also ask the assistant to add or remove either widget. Use **Undo layout change** to restore the previous layout or **Reset layout** to restore the defaults. **Recent layout activity** shows up to eight local outcomes. See [RVL-021](../../issues/54).

## Goals
- Inspect GA WebSocket events and learn the session lifecycle.
- Talk to `gpt-realtime-2.1-mini` using text and push-to-talk audio.
- Experiment with prompts, transcripts, VAD, barge-in and safe local function calling.
- Measure latency, usage and estimated costs without storing private conversation data.

## Stack
The single desktop module uses Java 27, JavaFX, the Gradle wrapper and JUnit. The build selects an installed Java 27 toolchain, and CI uses Eclipse Temurin. Exact versions are pinned in [build.gradle](build.gradle), [gradle-wrapper.properties](gradle/wrapper/gradle-wrapper.properties) and the [build workflow](.github/workflows/build.yml). The Realtime transport uses JDK HttpClient/WebSocket and Jackson. Microphone capture and speaker playback use Java Sound.

## Documentation
See the [UI design specification](DESING.md) for the approved dark JavaFX workspace, component behavior and visual acceptance criteria.

The [MVP learning and verification guide](docs/wiki/MVP-Learning-Guide.md) maps older course examples to GA and walks through offline verification and optional live smoke tests.

The [documentation home](docs/wiki/Home.md) is the canonical, version-controlled wiki-ready source.
See [roadmap](docs/wiki/Roadmap.md), [architecture](docs/wiki/Architecture.md), [decisions](docs/wiki/Architecture-Decisions.md), [security](docs/wiki/Security-and-Cost.md) and [testing](docs/wiki/Testing.md).

## Development

See the [project agent workflow](.agents/README.md) and the [40-file pull request guard](docs/verification/pr-size-guard.md) for development and review guidance.

Install a released JDK 27 and point `JAVA_HOME` to it. The first build downloads Gradle and the pinned dependencies. On Windows, use `gradlew.bat`.

```sh
./gradlew clean build
./gradlew run
```

`./gradlew test` runs the JUnit tests with JavaFX's headless backend and a fake Realtime transport. The build, app launch and tests require no API key. `run` opens a desktop window, while `test` also works without a display.

Edit [workspace.fxml](src/main/resources/io/github/stevdrey/realtimevoicelab/ui/workspace.fxml) for layout and [styles.css](src/main/resources/styles.css) for styling.

### Linux desktop and audio prerequisites

- For the desktop window, use a graphical session with GTK 3. The package is `gtk3` on Fedora and `libgtk-3-0t64` on Ubuntu 24.04.
- For Java Sound, use a working ALSA setup with `libasound` (`alsa-lib` on Fedora, `libasound2t64` on Ubuntu 24.04). On PipeWire desktops, use your distribution's ALSA integration, such as `pipewire-alsa` on Fedora.
- Select your default input and output in your desktop sound settings. Each device must expose signed mono PCM16 at 24 kHz in little-endian byte order. `arecord -l` from `alsa-utils` can list ALSA capture hardware. The app opens without audio hardware, and tests use synthetic PCM.

Set `OPENAI_API_KEY` in your local process environment only for an explicitly authorized live test after session limits are in place. Keep the key out of commits and prompts. For those tests, use headphones, the lowest-cost model, and short sessions.

See the testing guide for [push-to-talk controls](docs/wiki/Testing.md#rvl-004-push-to-talk-verification), [offline playback and transcript verification](docs/wiki/Testing.md#rvl-005-playback-and-transcript-verification) and the [manual text smoke](docs/wiki/Testing.md#rvl-003-manual-text-smoke).

[Backlog](../../issues) · [Official Realtime guide](https://developers.openai.com/api/docs/guides/realtime)
