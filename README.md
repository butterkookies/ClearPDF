# ClearPDF

A minimal, offline-first, ad-free Android document viewer for **PDF**, **DOCX**, and **PPTX** files.

## Why ClearPDF?
- **Zero ads, zero tracking, zero storage permissions** — opens PDF, DOCX, and PPTX files via Android's Storage Access Framework (`OpenDocument`) and system intents (`ACTION_VIEW` & `ACTION_SEND`).
- **Fast in-app updates** — silently checks GitHub Releases once per app launch and streams new APKs directly into Android's `PackageInstaller` with a live progress bar (plus a one-tap browser fallback).
- **Lean APK packaging** — English-only resources, stripped unused metadata/Kotlin builtins, no `profileinstaller` bloat, and APK Signature Scheme v2 + v3 for faster downloads and installs.
- **Lightweight APK** — uses Android's built-in `PdfRenderer` for PDFs and zero-dependency OOXML parsers (`ZipInputStream` + sandboxed offline `WebView`) for `.docx` and `.pptx` files.
- **Fast, focused reading** — smooth scrolling, pinch/double-tap zoom, page/slide scrubber, jump-to-page/slide dialog, night reading mode, print, share, and automatic resume-from-last-page/slide.

## Install the APK
- **Latest release**: https://github.com/butterkookies/ClearPDF/releases/latest
- **Direct download (v1.3.0)**: https://github.com/butterkookies/ClearPDF/releases/download/v1.3.0/ClearPDF-v1.3.0.apk

1. Download **ClearPDF-v1.3.0.apk** onto your Android phone (Android 8.0 / API 26+).
2. Tap the APK to install (allow **Install unknown apps** if prompted).
3. Open any downloaded PDF, DOCX, or PPTX and choose **ClearPDF** → **Always** (optional).

## Build from Source
Requires JDK 17+ and Android SDK Platform 35.

```bash
cd clear-pdf
./gradlew testDebugUnitTest
./gradlew assembleRelease
```

The release APK is written to `app/build/outputs/apk/release/app-release.apk`.

### Release Signing
To sign with your own keystore, copy your PKCS12 keystore into `clear-pdf/release.keystore` and create `clear-pdf/keystore.properties` (both are gitignored):

```properties
storeFile=release.keystore
storePassword=YOUR_STORE_PASSWORD
keyAlias=clearpdf
keyPassword=YOUR_KEY_PASSWORD
```

Alternatively, pass `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` as environment variables (used by `.github/workflows/build-apk.yml`).

## Architecture
- `domain/` — pure Kotlin math, OOXML parsers (`OoxmlArchive`, `DocxParser`, `PptxParser`), `DocumentType`, `ReleaseUpdate`, and `RecentDocument`, covered by JVM unit tests.
- `data/` — `PdfDocumentRepository`, `PdfDocumentHandle`, `OfficeDocumentRepository`, `PageBitmapCache`, `UpdateChecker`, and `RecentDocumentsStore`.
- `ui/` — `MainActivity` (SAF picker + recent files), `PdfViewerActivity` (PDF reader), `OfficeViewerActivity` (sandboxed offline DOCX/PPTX reader), `UpdatePromptController`, `ZoomablePdfRecyclerView`, `PdfPageAdapter`, and `PdfUriPrintAdapter`.

## Scalability Notes
- Encrypted PDFs are supported natively on Android 15+ (API 35+) via `android.graphics.pdf.LoadParams`.
- Large documents lazily probe page dimensions beyond page 150 and cap rendered bitmaps at 2560px to keep memory usage bounded.
- Swapping in a custom renderer backend (e.g., for annotations or text search) only requires changing `data/PdfDocumentRepository.kt` and `data/PdfDocumentHandle.kt`.
