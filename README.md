# Gesprächsprotokoll (Android)

Nimmt Gespräche auf, erkennt **wer wann spricht** und **transkribiert** – komplett **offline auf dem Gerät**
(kein Cloud-Dienst, die Aufnahmen verlassen das Handy nicht).

| Schritt | Technik |
|---|---|
| Aufnahme | `AudioRecord`, 16 kHz mono, Foreground-Service (läuft bei gesperrtem Bildschirm weiter) |
| Sprechererkennung | [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx): pyannote-segmentation-3.0 + 3D-Speaker-Embeddings + Clustering |
| Transkription | Whisper *small* (int8, mehrsprachig, Deutsch voreingestellt) via sherpa-onnx |
| UI | Jetpack Compose: Aufnahmeliste, Transkript je Sprecher (farbig), Sprecher umbenennen, Tippen = ab dort abspielen, Teilen |

Ablauf: Aufnehmen → Stopp → die App wertet die Aufnahme aus (Sprecher + Text). Das ist **keine Live-Transkription**;
die Auswertung dauert je nach Handy grob 0,5–2× der Aufnahmedauer.

## Bauen

1. Android Studio (Koala oder neuer) / JDK 17 + Android SDK 35.
2. sherpa-onnx holen: `./scripts/fetch_sherpa.sh` (legt `app/libs/sherpa-onnx.aar` bzw. jniLibs + Kotlin-Quellen an)
3. `./gradlew assembleDebug` bzw. in Android Studio auf ein Gerät starten (arm64 empfohlen, mind. ~4 GB RAM).
4. Beim ersten Start in der App „Modelle herunterladen“ (~450 MB, einmalig).

## Hinweise / Grenzen

- **Status: nicht kompiliert/getestet.** Der Code wurde in einer Umgebung ohne Android SDK geschrieben.
  Rechne mit kleinen Anpassungen beim ersten Build (v. a. Parameternamen der sherpa-onnx-Kotlin-API je nach Version,
  Modell-URLs in `ModelManager.kt`).
- Sprecher-Embedding-Modell ist 3D-Speaker (zh/en trainiert); funktioniert i. d. R. auch für Deutsch. Wenn die Trennung
  schlecht ist: Sprecheranzahl in der App fest einstellen (2–5) statt „Auto“.
- Ganze Aufnahme wird für die Auswertung in den Speicher geladen (`largeHeap`); sehr lange Aufnahmen (> 1–2 h) sind riskant.
- Whisper „base“ statt „small“ (`ModelManager.WHISPER`) → schneller, kleiner, ungenauer.
- **Recht:** Gespräche nur mit Einwilligung aller Beteiligten aufnehmen (in DE: § 201 StGB).

## Danksagung

Der Resampler (gefensterter Sinc-Tiefpass + lineare Interpolation) und die Idee, lange Audiostücke an der
leisesten Stelle statt hart zu trennen, stammen aus dem MIT-lizenzierten Projekt
[notune/android_transcribe_app](https://github.com/notune/android_transcribe_app) (© 2025 Noah Mühl).
