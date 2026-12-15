# D.O.O.M — Android AI Command System

D.O.O.M is an Android assistant built with Flutter and Kotlin. This repository is being rebuilt around a unified Doctor Doom-inspired identity: obsidian surfaces, forged-metal typography, emerald system accents, and restrained crimson warnings.

## Product direction

- **DOOM Core HUD** — voice-first command surface with live listening, thinking, execution, and speaking states.
- **DOOM Mask HUD** — alternate armored visual interface.
- **EXECUTE mode** — delegates supported multi-step phone tasks to the automation engine.
- **INTEL mode** — conversational AI chat.
- **DOOM mode** — voice-first DOOM persona and command handling.
- **AI providers** — configurable OpenAI-compatible endpoints, including local Ollama when reachable from the phone.
- **Voice** — speech recognition and selectable offline/neural text-to-speech options.
- **Operator tools** — task history, notes, reminders, todos, workflows, overlay controls, and supported Android integrations.
- **Tactical settings** — provider configuration, voice/persona settings, permissions, privacy controls, and optional integrations.

Some capabilities depend on Android permissions, supported hardware, a configured AI provider, network availability, or companion services. The app does not bypass Android security restrictions. Background microphone reliability is still under active development and is not guaranteed after force-stop or task removal.

## Design system

- Obsidian black and deep graphite foundations
- Emerald green as the primary DOOM system color
- Forged silver for secondary information
- Crimson for high-priority warnings
- High-contrast mobile layouts and glass/metal surfaces
- DOOM-specific launcher icon, splash screen, onboarding, HUD, and settings

## Build

Requirements:
- Flutter stable (Dart SDK constraint is defined in `pubspec.yaml`)
- Android SDK and Java version supported by the selected Android Gradle Plugin

From the repository root:

```bash
flutter pub get
flutter analyze
flutter test
flutter build apk --debug
```

The GitHub Actions workflow at `.github/workflows/doom-android-ci.yml` runs analysis, tests, and a debug APK build for the `doom-rebuild` branch and pull requests targeting `master`.

## Android permissions and setup

On first launch, grant only the permissions needed for the features you intend to use. Android Accessibility access is required for supported cross-app automation. Microphone access is required for voice commands. Overlay permission is required for the floating control bubble. Some tools need additional permissions or compatible hardware.

Configure an AI provider in **Settings → AI Provider**. For local Ollama, the phone must be able to reach the Ollama host over the local network; `127.0.0.1` refers to the phone itself, not another computer.

## Project status

The DOOM identity and follow-up interface rebuild have been merged into `master`. The Android debug APK has passed the repository CI checks (Dart analysis, Flutter tests, and APK build). A passing test suite does not by itself prove every Android hardware integration works on every phone. Background microphone reliability remains limited and is not guaranteed after force-stop or task removal.
