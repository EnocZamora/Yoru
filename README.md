<div align="center">

# Yoru

**Reproductor ligero y modular para Android**

[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?logo=kotlin&logoColor=white&style=flat-square)](https://kotlinlang.org)
[![Android](https://img.shields.io/badge/Android-API%2024%2B-3DDC84?logo=android&logoColor=white&style=flat-square)](https://developer.android.com)
[![Android CI](https://github.com/EnocZamora/Yoru/actions/workflows/android.yml/badge.svg)](https://github.com/EnocZamora/Yoru/actions/workflows/android.yml)
[![License](https://img.shields.io/badge/License-MIT-F3ECE1?style=flat-square)](LICENSE)

Cliente/reproductor experimental con enfoque en reproducción web móvil y arquitectura modular de fuentes configurables.

</div>

---

## Descarga

[![Descargar APK](https://img.shields.io/badge/Descargar-APK-0B0B0D?style=for-the-badge&logo=android&logoColor=3DDC84)](https://github.com/EnocZamora/Yoru/releases/latest)

También puedes descargar el APK generado desde la pestaña **[Actions](https://github.com/EnocZamora/Yoru/actions)** del repositorio, en el artefacto `Yoru-release-apk` de la ejecución más reciente.

## Características

- **Reproducción híbrida**: Media3 (ExoPlayer) para streams directos HLS/MP4 y respaldo efímero en WebView para embeds que requieren JavaScript.
- **Ahorro de datos**: modos `OFF`, `CELLULAR` y `ALWAYS`; limita resolución/bitrate en Media3, evita descargar portadas nuevas y bloquea anuncios, trackers y recursos secundarios en el reproductor web.
- **Biblioteca local**: favoritos y "Ver después" con almacenamiento propio (`SharedPreferences` + JSON), sin cuentas ni servicios externos.
- **Modo oscuro OLED**: paleta oscura de alto contraste (`#0B0B0D`, `#17171A`, `#2A2A2F`, `#F3ECE1`, `#9A9AA2`) pensada para pantallas OLED.
- **Ligero para hardware modesto**: sin Compose, Glide, Coil ni Room; portadas con caché en memoria/disco y muestreo de bitmap.
- **Fuentes configurables**: agrega, edita y activa fuentes desde la app; no hay fuentes ni APIs de terceros integradas.

## Stack técnico

- **Lenguaje**: Kotlin
- **UI**: XML + ViewBinding + Material 3
- **Reproducción**: AndroidX Media3 (ExoPlayer + HLS)
- **Red y parsing**: OkHttp + Jsoup
- **Persistencia**: SharedPreferences + `org.json`
- **Build**: Gradle 8.7 · Android Gradle Plugin 8.5.2 · minSdk 24 · targetSdk 34

## Compilación

Los builds se generan en GitHub Actions mediante `.github/workflows/android.yml`. Para compilar localmente necesitas JDK 17 y Android SDK con API 34:

```bash
./gradlew assembleRelease
```

El APK resultante se encuentra en `app/build/outputs/apk/release/`. En CI se firma con la keystore de debug para que el artefacto sea instalable directamente.

## Licencia

Este proyecto se distribuye bajo licencia [MIT](LICENSE).

## Descargo de responsabilidad

Yoru es un cliente/reproductor experimental enfocado en reproducción web móvil y arquitectura modular de fuentes, y **no aloja, sube, indexa ni distribuye archivos multimedia**.

Las fuentes y URLs son configurables por el usuario, quien es responsable de cumplir las leyes y los términos aplicables de su jurisdicción. El autor (**Ezequiel**) no asume responsabilidad por el uso indebido de terceros ni por la disponibilidad o legalidad de sitios externos.

---

<div align="center">

Hecho por **Ezequiel**

</div>
