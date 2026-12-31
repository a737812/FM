<p align="center">
  <img src="art/launcher_icon.png" width="128" height="128" alt="FM icon" />
</p>

<h1 align="center">FM · File Manager</h1>

<p align="center"><b>An open source dual-pane file manager and reverse-engineering toolbox for Android</b></p>
<p align="center"><i>Free · No ads · No paywalls · GPLv3</i></p>

<p align="center">
  <a href="https://github.com/a737812/FM/releases/latest"><img src="https://img.shields.io/github/v/release/a737812/FM?color=2B6CF6&label=version" alt="Latest release" /></a>
  <a href="https://github.com/a737812/FM/actions/workflows/android.yml"><img src="https://github.com/a737812/FM/actions/workflows/android.yml/badge.svg" alt="CI" /></a>
  <img src="https://img.shields.io/badge/Android-6.0%2B%20(API%2023)-3DDC84?logo=android&logoColor=white" alt="Android 6.0+" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPLv3-blue.svg" alt="GPLv3" /></a>
  <img src="https://img.shields.io/badge/package-io.fm-2B6CF6" alt="Package io.fm" />
</p>

<p align="center">
  <a href="https://github.com/a737812/FM/releases/latest"><b>⬇️ Download APK</b></a> ·
  <a href="https://a737812.github.io/FM/"><b>🌐 Website</b></a> ·
  <a href="https://github.com/a737812/FM"><b>🐙 Source</b></a> ·
  <a href="https://github.com/a737812/FM/issues"><b>💬 Issues</b></a> ·
  <b><a href="README.md">简体中文</a></b>
</p>

---

## What is FM

**FM (File Manager)** is an open source dual-pane Android file manager (Android 6.0+) that also ships a
full toolbox for APK / DEX / ARSC / ELF / archive inspection and editing.

FM is a deep customization of **OpenManager** (`com.y.om`, the open-source alternative to MT Manager).
It keeps the file-system core and reverse-engineering engines, and rebuilds the identity, experience,
update channel and release pipeline around FM.

- **Package**: `io.fm`
- **Version**: `1.0.0`
- **Icon**: the original FM launcher icon, unmodified
- **Source**: <https://github.com/a737812/FM> (GPLv3)
- **Website**: <https://a737812.github.io/FM/>
- **Builds**: everything is built, tested, signed and published by **GitHub Actions**

## Features

| Area | Highlights |
| :--- | :--- |
| Dual-pane file manager | Two panes, tabs, drag & drop copy/move, bookmarks, history, batch rename, recycle bin |
| Providers | Local, Root (KernelSU/Magisk/APatch), Shizuku, SFTP, FTP, SMB, WebDAV, USB OTG |
| Archives & images | ZIP / 7z / RAR / TAR / GZ / XZ / IMG / ISO and partition images |
| Reverse engineering | APK editor, DEX/Smali decompile & recompile, ARSC editor, AXML repair, ELF/SO analysis, hex editor |
| Viewers | Code editor, SQLite browser, PDF, images, 4K video, fonts, Markdown |
| Terminal | Built-in terminal, SSH / Telnet, rootless proot Linux, Python plugins |
| App manager | Installed & system apps, backup/restore, components, running processes, firewall |
| Security | Vault, signature verification, script auditing, protected run sandbox |
| Extensions | Plugin store, themes, icon packs, MCP automation API, web access |

## FM customization

1. **New identity** — package `io.fm`, app name `FM`, dedicated signing key, fully isolated from
   upstream `com.y.om` (both can be installed side by side).
2. **All artwork from the one original icon** — launcher, adaptive icon, about-page logo, website
   icons and shortcuts are all derived (scaled, never redrawn) from the original FM icon.
3. **Own update channel** — in-app update checks point at this repository's GitHub Releases and
   pick `FM-v<version>-release.apk`.
4. **Branded About & Settings** — author, website, source and privacy links point at FM; the
   upstream author's donation card is hidden; Settings gained an **FM** category with website,
   source and feedback shortcuts.
5. **Release pipeline** — GitHub Actions runs unit tests, builds debug/release APKs, verifies the
   bundled MCP plugin, publishes a Release for every `v*` tag, and deploys the multilingual
   website to GitHub Pages.
6. **Upstream ecosystem kept** — GPLv3 license, copyright notices and OpenManager plugin
   compatibility are preserved.

## Install

Download `FM-v1.0.0-release.apk` from
[Releases](https://github.com/a737812/FM/releases/latest). Only artifacts built by GitHub Actions
are published.

## Build

Local builds need JDK 21, Android SDK platform 37, Rust (cargo/rustup); the NDK is downloaded by
Gradle automatically:

```bash
git clone https://github.com/a737812/FM.git
cd FM
./gradlew assembleRelease
./gradlew testDebugUnitTest
```

## Signing (one permanent key, forever)

Every FM build — Release and Debug, local and on GitHub Actions — is signed with the same
`keystore/fm.jks` (alias `fm`). This is a hard rule:

- **Never change the key**: replacing or regenerating it would break in-place upgrades for
  installed users.
- `signing.gradle` is locked to `keystore/fm.jks`; `signing.properties` / environment overrides
  are no longer accepted.
- CI verifies the keystore fingerprint before the build and checks each APK with `apksigner`
  after it; any mismatch fails the build.

Release certificate SHA-256 (the only signature of this repository):

```
1A:AB:67:2F:EF:C5:32:6C:54:21:7A:DE:E2:59:66:16:8B:5A:44:6D:84:96:FB:BC:DF:B4:0B:E9:E2:4F:8B:BC
```

## Credits & License

FM is based on [OpenManager](https://github.com/uamo11/OpenManager) (mirror:
<https://gitee.com/geeksy/OpenManager>), which itself derives from
[Material Files](https://github.com/zhanghai/MaterialFiles) by Hai Zhang.

Licensed under **GPLv3** — see [LICENSE](LICENSE).
