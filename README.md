<p align="center">
  <img src="art/launcher_icon.png" width="128" height="128" alt="FM 图标" />
</p>

<h1 align="center">FM · 文件管理器</h1>

<p align="center"><b>为 Android 打造的开源双面板文件管理器与逆向工程工具箱</b></p>
<p align="center"><i>免费 · 无广告 · 无付费墙 · 完全开源（GPLv3）</i></p>

<p align="center">
  <a href="https://github.com/a737812/FM/releases/latest"><img src="https://img.shields.io/github/v/release/a737812/FM?color=2B6CF6&label=%E7%89%88%E6%9C%AC" alt="最新版本" /></a>
  <a href="https://github.com/a737812/FM/actions/workflows/android.yml"><img src="https://github.com/a737812/FM/actions/workflows/android.yml/badge.svg" alt="CI 状态" /></a>
  <img src="https://img.shields.io/badge/Android-6.0%2B%20(API%2023)-3DDC84?logo=android&logoColor=white" alt="Android 6.0 或更高版本" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/%E8%AE%B8%E5%8F%AF%E8%AF%81-GPLv3-blue.svg" alt="GPLv3 许可证" /></a>
  <img src="https://img.shields.io/badge/%E5%8C%85%E5%90%8D-io.fm-2B6CF6" alt="包名 io.fm" />
</p>

<p align="center">
  <a href="https://github.com/a737812/FM/releases/latest"><b>⬇️ 下载 APK</b></a> ·
  <a href="https://a737812.github.io/FM/"><b>🌐 官方网站</b></a> ·
  <a href="https://github.com/a737812/FM"><b>🐙 GitHub 源码</b></a> ·
  <a href="https://github.com/a737812/FM/issues"><b>💬 问题反馈</b></a>
</p>

<p align="center">
  <a href="#功能">功能</a> · <a href="#fm-深度定制">FM 深度定制</a> · <a href="#安装">安装</a> ·
  <a href="#构建">构建</a> · <a href="#签名">签名</a> · <a href="#致谢与许可证">致谢与许可证</a> ·
  <b><a href="README_en.md">English</a></b>
</p>

---

## 什么是 FM

**FM（File Manager）** 是一款运行在 Android 6.0+ 上的开源双面板文件管理器，同时是一套面向
APK / DEX / ARSC / ELF / 压缩包的逆向与编辑工具箱。

FM 基于 **OpenManager**（`com.y.om`，MT 管理器的开源平替）深度定制，沿用其完整的文件系统内核与
逆向引擎，并在品牌、交互、默认体验、更新链路与发布流水线上做了系统地重做。

- **包名**：`io.fm`
- **版本**：`1.0.0`
- **图标**：原版 FM 图标（不做任何修改）
- **开源**：<https://github.com/a737812/FM>（GPLv3）
- **官网**：<https://a737812.github.io/FM/>
- **构建**：全部由 **GitHub Actions** 自动构建、测试、签名并发布

## 功能

| 模块 | 能力 |
| :--- | :--- |
| 双面板文件管理 | 左右双面板、多标签、拖拽复制/移动、收藏、历史、批量重命名、回收站 |
| 文件系统协议 | 本地、Root（KernelSU/Magisk/APatch）、Shizuku、SFTP、FTP、SMB、WebDAV、OTG |
| 压缩与镜像 | ZIP / 7z / RAR / TAR / GZ / XZ / IMG / ISO / 分区镜像浏览与解包 |
| 逆向工具 | APK 解析与编辑、DEX/Smali 反编译与回编译、ARSC 资源编辑、AXML 修复、ELF/SO 分析、Hex 编辑 |
| 查看器 | 文本/代码编辑器（语法高亮、搜索替换）、SQLite 查看器、PDF、图片、4K 视频、字体、Markdown |
| 终端 | 内置终端、SSH / Telnet、免 Root 的 proot Linux、Python 插件运行时 |
| 应用管理 | 应用列表、预装软件、备份/恢复、权限与组件查看、运行中进程、防火墙 |
| 安全与隐私 | 保险库（加密文件）、安装包签名校验、脚本审计、受保护运行沙箱 |
| 扩展 | 插件商店、主题、图标包、MCP 自动化接口、Web 访问 |

更多细节见官网与 `docs/` 目录。

## FM 深度定制

FM 不是简单改个名字的“套壳”，而是在 OpenManager 之上做的一组系统化定制：

1. **全新身份**
   - 包名 `io.fm`、应用名 `FM`、独立签名证书，与上游 `com.y.om` 完全隔离，可共存安装。
   - 全量替换应用图标、关于页 Logo、官网图标、启动器快捷方式图标，全部来自同一张原版图标原图，
     不改动图形本身（仅按 Android 各密度/自适应图标规范等比派生）。
2. **自建更新链路**
   - 应用内“检查更新”改指向本仓库的 GitHub Releases，自动识别 `FM-v<版本>-release.apk`。
   - 发布工作流会给每个 tag 自动生成 Release、APK 与 SHA-256 校验文件。
3. **品牌化的关于页与设置**
   - “关于”页：作者、官网、源码、隐私政策全部指向 FM 自有渠道；隐藏了上游作者的捐赠卡片。
   - 设置新增 **FM** 分类：一键打开官网、源码仓库、问题反馈。
4. **独立签名**
   - 新增 `keystore/fm.jks`（RSA 2048，有效期 10000 天）作为 FM 的唯一签名，CI 与本地构建
     均默认使用它；调试版与发布版同签名，覆盖安装无需卸载。
5. **发布流水线**
   - GitHub Actions：单元测试 → 构建 Debug/Release → 校验 MCP 插件 → 发布 Release → 部署官网。
   - 官方网站（GitHub Pages）在每次 `main` 分支更新后自动构建多语言静态页并部署。
6. **上游生态兼容**
   - 保留 GPLv3 许可、版权声明与上游致谢；插件仓库仍兼容 OpenManager 插件生态。

## 安装

1. 打开 [Releases](https://github.com/a737812/FM/releases/latest) 下载 `FM-v1.0.0-release.apk`。
2. 安装并允许“安装未知来源应用”。
3. 首次启动授予存储权限即可使用；Root / Shizuku 功能按需授权。

> 由于 FM 使用独立包名 `io.fm`，它可以与原版 OpenManager / MT 管理器同时安装、互不影响。
> 本仓库只发布 GitHub Actions 构建的产物，不提供任何第三方分发的安装包。

## 构建

一切构建都在 GitHub 上进行：

- 推送 `main` → 自动跑单元测试并打包 Debug/Release APK（Artifacts）。
- 推送 `v*` 标签 → 额外自动发布 GitHub Release，并把安装包回填到官网。

本地复现构建需要：JDK 21、Android SDK（platform 37）、Rust（带 cargo/rustup），以及可自动下载的 NDK：

```bash
git clone https://github.com/a737812/FM.git
cd FM
./gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest      # 单元测试
```

## 签名（永久同一签名）

FM 的**所有**构建（Release 与 Debug、本地与 GitHub Actions）都使用仓库内同一把密钥 `keystore/fm.jks`
（别名 `fm`）。这是一条铁律：

- **永不更换签名**：更换或重新生成密钥会让已安装用户无法覆盖升级，是禁忌。
- `signing.gradle` 已锁死为只读 `keystore/fm.jks`，不再接受 `signing.properties` / 环境变量覆盖。
- CI 每次构建前后各校验一次：先校验 keystore 指纹，再用 `apksigner` 校验产出的 APK 证书，不一致直接失败。

发布证书 SHA-256（也是本仓库唯一签名）：

```
1A:AB:67:2F:EF:C5:32:6C:54:21:7A:DE:E2:59:66:16:8B:5A:44:6D:84:96:FB:BC:DF:B4:0B:E9:E2:4F:8B:BC
```

## 目录结构

| 目录 | 内容 |
| :--- | :--- |
| `app/src/main/java/me/zhanghai/android/files/filelist` | 文件浏览器、面板与文件操作 |
| `app/src/main/java/me/zhanghai/android/files/provider` | 本地 / Root / 压缩包 / SFTP / FTP / SMB / WebDAV |
| `app/src/main/java/me/zhanghai/android/files/viewer` | 文本、DEX、ARSC、Hex、SQLite、PDF、视频等查看器 |
| `app/src/main/java/me/zhanghai/android/files/terminal` | 终端、SSH、Telnet 与受保护运行 |
| `app/src/main/java/me/zhanghai/android/files/appmanager` | 应用、预装软件、备份与检测 |
| `app/src/main/java/me/zhanghai/android/files/vault` | 保险库 |
| `native/` | Rust 原生引擎：解压、保险库、沙箱、防火墙、内核探针 |
| `web/` + `tools/web-build.mjs` | 官方网站多语言静态站（GitHub Pages） |
| `.github/workflows/android.yml` | GitHub Actions 构建 / 发布 / 官网部署 |

## 致谢与许可证

FM 基于下列开源项目：

- [OpenManager](https://github.com/uamo11/OpenManager)（及镜像 <https://gitee.com/geeksy/OpenManager>）——
  FM 的直接上游，提供了双面板文件管理器与逆向工具的完整实现。
- [Material Files](https://github.com/zhanghai/MaterialFiles)（Hai Zhang / zhanghai）——
  OpenManager 的 UI 与文件提供者架构来源。

本项目沿用 **GPLv3** 许可证，详见 [LICENSE](LICENSE)。使用、修改、分发请遵守 GPLv3 的署名与开源义务。
