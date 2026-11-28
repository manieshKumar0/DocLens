<p align="center">
  <img src="app/src/main/res/drawable/app_logo.png" width="120" alt="DocLens Logo" />
</p>

<h1 align="center">DocLens</h1>

<p align="center">
  <strong>Offline-First OCR Document Scanner, Multi-Format Exporter &amp; Freeform PDF Signer for Android with Batch Edge Detection, ML Kit OCR, and Optional Gemini AI Pro &amp; Cloud Sync</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%20(API%2024%2B)-3DDC84?style=flat&amp;logo=android&amp;logoColor=white" alt="Platform Android API 24+" />
  <img src="https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?style=flat&amp;logo=kotlin&amp;logoColor=white" alt="Kotlin 2.4.21" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat&amp;logo=jetpackcompose&amp;logoColor=white" alt="Jetpack Compose Material 3" />
  <img src="https://img.shields.io/badge/Formats-8%20Import%20%26%20Export-F59E0B?style=flat" alt="8 Import and Export Formats" />
  <br />
  <img src="https://img.shields.io/badge/Mode-Offline--First%20%7C%20Optional%20AI%20%26%20Cloud-10B981?style=flat" alt="Offline-First Mode" />
</p>

---

## Overview

**DocLens** is an offline-first Kotlin and Jetpack Compose document scanner and manager built around CameraX batch scanning, automatic perspective edge detection, offline ML Kit text recognition, a freeform multi-touch signature engine, and multi-format document conversion—with optional Gemini AI Pro vision enhancement and Google Sign-In cloud sync.

---

## Key Features

- **CameraX Batch Scanner & Studio**: Live camera capture with tap-to-focus, torch toggle, shutter feedback, auto corner detection, perspective warp, smooth 90° page rotation, and 4 image filters (`Original`, `Magic Color`, `Grayscale`, `Crisp B&W`).
- **Offline ML Kit OCR & OCR Lab**: Fast on-device text extraction across multi-page scans, imported PDFs, Word/Slides/Text/Markdown/CSV files, and gallery photos—plus a dedicated OCR Lab for standalone image-to-text editing.
- **Freeform Signature Pad & Multi-Touch Placement**: Draw signatures with customizable ink color and tip weights, place with two-finger pinch/drag/360° twist or minimalist corner handles for independent width/height resizing, and tap any existing signature on a page to adjust or delete it.
- **8-Format Direct Export & Share**: Save directly to `Downloads/DocLens`, pick a custom folder or Google Drive via SAF, or share across apps in **PDF**, **DOCX**, **PPTX**, **MD**, **TXT**, **CSV**, **JPG**, and **PNG**.
- **Organized Document Vault**: Search across titles, tags, and extracted OCR text, and filter quickly by extension (`PDF`, `DOCX`, `PPT`, `CSV`, `JPG`, `MD`, `PNG`, `TXT`).
- **Optional Gemini AI Pro & Cloud Vault**: Structured Markdown cleanup and key-field extraction powered by Firebase AI Logic + App Check, plus optional Google Sign-In (`CredentialManager`) and user-scoped Firestore metadata sync.
- **Adaptive Material 3 UI**: Edge-to-edge layout, light and dark themes with matching vault artwork, custom bundled typography (`Secular One`, `Space Grotesk`, `Plus Jakarta Sans`, `JetBrains Mono`), and responsive tablet/foldable support.

---

## Supported Document Formats

| Format | Extension | Import &amp; Preview | OCR / Text Edit | Direct Export &amp; Share |
| :--- | :--- | :---: | :---: | :---: |
| **PDF** | `.pdf` | ✅ | ✅ | ✅ |
| **Word** | `.docx` / `.doc` | ✅ | ✅ | ✅ (`.docx`) |
| **PowerPoint** | `.pptx` / `.ppt` | ✅ | ✅ | ✅ (`.pptx`) |
| **CSV Table** | `.csv` | ✅ | ✅ | ✅ |
| **Markdown** | `.md` | ✅ | ✅ | ✅ |
| **Plain Text** | `.txt` | ✅ | ✅ | ✅ |
| **JPEG Image** | `.jpg` / `.jpeg` | ✅ | ✅ | ✅ |
| **PNG Image** | `.png` | ✅ | ✅ | ✅ |

---

## Tech Stack

- **Language & Build**: Kotlin `2.4.21`, Android Gradle Plugin `9.1.1`, KSP `2.3.5`, Version Catalog (`gradle/libs.versions.toml`)
- **UI & Design**: Jetpack Compose, Material Design 3, Navigation Compose, Coil `2.7.0`
- **Camera & Vision**: AndroidX CameraX `1.5.0`, Google ML Kit Text Recognition `16.0.1`, custom Bitmap perspective & filter engine
- **Local Persistence**: Room `2.7.0` (with non-destructive `MIGRATION_1_2`), DataStore Preferences `1.1.7`
- **Cloud & AI (Optional)**: Firebase AI Logic (Gemini), Firebase App Check, Firebase Auth + Jetpack Credential Manager, Cloud Firestore

---

## Project Structure

```text
app/src/main/java/com/example/
├── MainActivity.kt                  # Edge-to-edge host, navigation rail/bar & theme setup
├── cloud/                           # Optional Gemini AI Logic, App Check, Google Sign-In & Firestore sync
├── data/
│   ├── local/                       # Room database, entities, DAOs & DataStore preferences
│   └── repository/                  # Document vault, OCR, signature compositing & export pipelines
├── engine/                          # Perspective warp, filters, ML Kit OCR, PDF/DOCX/PPTX/CSV engines
├── ui/
│   ├── components/                  # SignaturePadSheet, FormatsCarousel, Vault cards
│   ├── screens/                     # Library, Scanner, DocumentDetail, OcrLab, CloudDrive & Settings
│   └── theme/                       # Material 3 colors, shapes & bundled font families
└── viewmodel/                       # MainViewModel & CloudSyncViewModel (StateFlow)
```

---

## Getting Started

### Prerequisites

- Android Studio (Meerkat / Narwhal or newer) with JDK 17+
- Android SDK 36 (`minSdk = 24`, `targetSdk = 36`)
- Gradle `9.x` (uses the system `gradle` toolchain or Android Studio sync)

### Setup & Build

1. **Clone the repository**:
   ```bash
   git clone <your-repo-url>
   cd <repo-folder>
   ```
2. **Environment & Firebase Configuration (Optional for Offline Mode)**:
   - Core scanning, OCR, signing, and local export work 100% offline with no configuration required.
   - To use **Gemini AI Pro** and **Cloud Sync**, ensure `app/google-services.json` is configured for your Firebase project with App Check and Firestore enabled (`firestore.rules` included at the project root).
   - Copy `.env.example` to `.env` if adding any optional local environment flags (never commit `.env` or keystores).
3. **Run Unit Tests & Build**:
   ```bash
   gradle :app:testDebugUnitTest --tests com.example.ExampleUnitTest
   gradle :app:assembleDebug
   ```

---

## Security & Privacy

- Offline document images, PDFs, and signatures stay inside app-private storage (`filesDir/doclens_vault`) unless explicitly exported or shared by the user.
- Firestore access is strictly gated behind authenticated Google Sign-In and enforced by zero-trust owner-scoped rules in `firestore.rules`.
- Local secrets (`.env`), build artifacts, and signing keystores are excluded via `.gitignore`.
