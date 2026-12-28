# ClearPDF

A minimal, offline, ad-free Android PDF viewer built with Kotlin and Android's native `PdfRenderer`.

## Why ClearPDF?
- **Zero ads, zero tracking, zero storage permissions** — opens PDFs via Android's Storage Access Framework (`OpenDocument`) and system intents (`ACTION_VIEW` for `application/pdf` and `.pdf` `application/octet-stream`, plus `ACTION_SEND`).
- **Opens downloaded PDFs directly** — registers as a system handler for `application/pdf` (`ACTION_VIEW` & `ACTION_SEND`) from Files, Downloads, browsers, mail, and chat apps.
- **Built-in update notifications** — silently checks GitHub Releases once per app launch (using `INTERNET` solely for HTTPS checks against `api.github.com`) and shows a clean popup when a newer release APK is available, with **Download APK**, **Later**, and **Skip version** options.
- **Lightweight APK** — uses Android's built-in `PdfRenderer` instead of bundling multi-megabyte native PDF engines.
- **Fast, focused reading** — smooth vertical scrolling, pinch-to-zoom & double-tap zoom with crisp tiled re-rendering, page scrubber, tap-to-jump page dialog, night reading mode, print, share, and automatic resume-from-last-page.

## Install the APK
- **Latest release**: https://github.com/butterkookies/ClearPDF/releases/latest
- **Direct download (v1.1.0)**: https://github.com/butterkookies/ClearPDF/releases/download/v1.1.0/ClearPDF-v1.1.0.apk

1. Download **ClearPDF-v1.1.0.apk** onto your Android phone (Android 8.0 / API 26+).
2. Tap the APK to install (allow **Install unknown apps** if prompted).
3. Open any downloaded PDF and choose **ClearPDF** → **Always** (optional).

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
- `domain/` — pure Kotlin math and models (`ZoomMath`, `PdfRenderSizing`, `RecentDocument`), covered by JVM unit tests.
- `data/` — `PdfDocumentRepository` (direct `ParcelFileDescriptor` + seekable cache fallback for pipes), `PdfDocumentHandle` (mutex-serialized `ARGB_8888` rendering), `PageBitmapCache` (heap-aware LRU cache), and `RecentDocumentsStore` (SharedPreferences + JSON codec).
- `ui/` — `MainActivity` (SAF picker + recent files), `PdfViewerActivity` (edge-to-edge reader, HUD toggle, jump-to-page, share, print, night mode), `ZoomablePdfRecyclerView`, `PdfPageAdapter`, and `PdfUriPrintAdapter`.

## Scalability Notes
- Encrypted PDFs are supported natively on Android 15+ (API 35+) via `android.graphics.pdf.LoadParams`.
- Large documents lazily probe page dimensions beyond page 150 and cap rendered bitmaps at 2560px to keep memory usage bounded.
- Swapping in a custom renderer backend (e.g., for annotations or text search) only requires changing `data/PdfDocumentRepository.kt` and `data/PdfDocumentHandle.kt`.
