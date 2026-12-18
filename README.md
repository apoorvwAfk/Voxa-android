# Voxa for Android

Native Kotlin + Jetpack Compose Android dictation app inspired by [bennettc1213/voxa](https://github.com/bennettc1213/voxa), built for phones and tablets (including Samsung DeX).

## Features
- **100% Native Jetpack Compose + Material 3 UI**: Adaptive tablet sidebar (`>= 680dp`) and phone bottom navigation.
- **Floating Assistant Overlay**: Liquid-glass floating ball and Samsung-style Edge Tab that morphs smoothly into a live 15-bar waveform dictation pill.
- **Dual Dictation Engines**: Built-in Android SpeechRecognizer (free, zero setup) or Groq Whisper + LLM cleanup modes (`Clean`, `Email`, `Chat`, `Prompt`, `Notes`, `Custom`, `Raw`).
- **Accessibility Auto-Paste**: Inserts dictated text directly at the cursor without overwriting empty placeholder hints, plus personal dictionary, voice snippets, and voice commands (`new line`, `new paragraph`, `press enter`).
- **Hands-Free `"Hey Voxa"` Wake Word**: Android SpeechRecognizer with phonetic/merged-word matching, automatic screen-off pause, and smart text-box-only gating (sleeps with 0% CPU when no editable text box or keyboard is visible).
- **Quick Settings Tile**: Start/stop dictation directly from the Android Quick Settings shade.

## Build Requirements
- JDK 17
- Android SDK (API 34, minSdk 26)
- Gradle 8.7 (or open directly in Android Studio)

## Building
```bash
# Debug APK
gradle assembleDebug

# Release APK (unsigned — sign with your own keystore)
gradle assembleRelease
```

## Project Structure
- `app/src/main/java/app/voxa/dictation/`
  - `MainActivity.kt` — App entry point, permissions, and service bindings
  - `VoxaEngine.kt` — Dictation pipeline, Groq/Android Speech orchestration, history, and stats
  - `VoxaOverlayService.kt` — Floating ball, Edge Tab, morph transition, and live waveform pill
  - `VoxaAccessibilityService.kt` — Cursor auto-paste and smart text-box visibility detection
  - `VoxaWakeWordManager.kt` — Hands-free `"Hey Voxa"` listener with screen-off & text-box gates
  - `VoxaTextProcessor.kt` — Voice commands, cleanup rules, dictionary, and snippet expansion
  - `VoxaGroqClient.kt` — Groq Whisper transcription and LLM formatting client
  - `VoxaRecorder.kt` — WAV audio capture and microphone device selection
  - `VoxaTileService.kt` — Android Quick Settings tile
  - `VoxaData.kt` — App configuration, history, dictionary, and snippet persistence
  - `ui/` — `VoxaApp.kt`, `SettingsScreen.kt`, `VoxaTheme.kt`
