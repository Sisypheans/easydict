# EasyDict

一个简洁、快速的 Android 离线词典，支持 MDict 词库、划词查询、在线发音与 Anki 制卡。

A clean, fast Android offline dictionary with MDict support, text selection lookup, online TTS, and Anki card creation.

---

## 中文

### 简介

EasyDict 是一款面向 Android 的本地词典应用。词库直接读取用户选择的 MDX / MDD 文件，不复制、不上传；查询、渲染、发音与制卡都在本机完成。

### 功能

- **MDict 词库**：支持 MDX / MDD / CSS / JS，批量导入、拖拽排序、启用与停用。
- **快速查询**：有序索引 + 二分查找，索引持久化缓存，冷启动无需重复解析大词库。
- **日语词形还原**：对齐 Yomitan 规则，联想列表同时展示原词与还原后的原型。
- **划词与快捷查询**：支持系统分享、`ACTION_PROCESS_TEXT`、ColorDict / BlueDict / Fora / 云词等外部词典协议，以及悬浮快捷查询。
- **发音**：本地 TTS、微软 Edge 在线合成、百度云短文本合成；引擎可拖动排序、独立开关，按顺序自动回退；在线音频缓存 7 天。
- **Anki**：按词典结构化抽取词条，生成与 Lapis 模板一致的卡片，支持预览编辑与静默写入。
- **历史与收藏**：记录查询次数，收藏支持导入 / 导出 JSON 备份。
- **主题**：浅色、深色、跟随系统。
- **更新**：从 GitHub Releases 检查并安装新版本，支持自动检查。

### 安装

从 [Releases](https://github.com/Sisypheans/easydict/releases) 下载最新 APK 安装。系统要求 Android 8.0（API 26）及以上。

应用不内置任何词典。首次使用请进入「词典管理」导入自己的 MDX / MDD 文件；相关 CSS / JS / MDD 会按同名文件自动配对。

### 构建

环境：JDK 17+、Android SDK 36。

```bash
git clone https://github.com/Sisypheans/easydict.git
cd easydict
./gradlew assembleRelease
```

Release 构建需要在本地 `gradle.properties` 中提供签名信息（该文件已被 `.gitignore` 排除，不会提交）：

```properties
RELEASE_STORE_FILE=keystore/easydict.jks
RELEASE_STORE_PASSWORD=******
RELEASE_KEY_ALIAS=easydict
RELEASE_KEY_PASSWORD=******
```

### 更新机制

发布新版本时：

1. 修改 `app/build.gradle.kts` 中的 `versionCode` 与 `versionName`；
2. 构建签名 APK；
3. 在 GitHub 创建 tag（如 `v1.1.0`）并上传 APK 作为 release asset。

客户端比较 release tag 与当前 `versionName`，下载 APK 后交由系统安装器完成更新。

### 隐私

- 词典文件只在本机读取，不会上传。
- 在线发音仅把待朗读文本发送给所选服务商（微软 / 百度）。
- 应用不收集统计信息，不包含广告或追踪 SDK。

### 开源协议

[GNU General Public License v3.0](LICENSE)（GPL-3.0）

Copyright (C) 2026 Sisypheans

本程序是自由软件：你可以依照自由软件基金会发布的 GNU 通用公共许可证（第 3 版或你选择的任何更新版本）的条款重新发布和/或修改它。本程序基于“有用”的目的发布，但**不提供任何担保**，甚至不提供适销性或特定用途适用性的默示担保。详见 [LICENSE](LICENSE)。

### 第三方组件

- [mdict4j](https://codeberg.org/miurahr/mdict4j)（MDX 解析基础，GPL-3.0，已裁剪并改写索引结构）
- [OkHttp](https://square.github.io/okhttp/)（Apache-2.0）
- [Jsoup](https://jsoup.org/)（MIT）
- [lzo-core](https://github.com/anarres/lzo)（Apache-2.0）

---

## English

### Overview

EasyDict is a local-first dictionary for Android. It reads MDX / MDD files directly from user-selected storage — no copying, no uploading. Lookup, rendering, pronunciation, and card creation all happen on device.

### Features

- **MDict dictionaries**: MDX / MDD / CSS / JS with batch import, drag-to-reorder, and per-dictionary toggles.
- **Fast lookup**: ordered key array + binary search, with a persisted index cache so large dictionaries are not re-parsed on every launch.
- **Japanese de-inflection**: follows Yomitan rules; suggestions show both the surface form and valid dictionary forms.
- **Selection & quick lookup**: system share, `ACTION_PROCESS_TEXT`, ColorDict / BlueDict / Fora / Yunci protocols, and a floating quick-query panel.
- **Pronunciation**: local TTS, Microsoft Edge online TTS, and Baidu Cloud TTS; engines can be reordered and toggled independently, with ordered fallback and 7-day audio caching.
- **Anki**: per-dictionary structured extraction, Lapis-compatible cards, preview editing, and silent direct add.
- **History & favorites**: query counts, plus JSON export / import for favorites.
- **Themes**: light, dark, or follow system.
- **Updates**: check and install new builds from GitHub Releases, with optional automatic checks.

### Install

Download the latest APK from [Releases](https://github.com/Sisypheans/easydict/releases). Android 8.0 (API 26) or newer is required.

No dictionaries are bundled. Import your own MDX / MDD files from **Dictionary Manager**; matching CSS / JS / MDD files are paired automatically by base name.

### Build

Requirements: JDK 17+ and Android SDK 36.

```bash
git clone https://github.com/Sisypheans/easydict.git
cd easydict
./gradlew assembleRelease
```

Release builds read signing credentials from a local `gradle.properties` (ignored by Git):

```properties
RELEASE_STORE_FILE=keystore/easydict.jks
RELEASE_STORE_PASSWORD=******
RELEASE_KEY_ALIAS=easydict
RELEASE_KEY_PASSWORD=******
```

### Release & update flow

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Build the signed APK.
3. Create a GitHub tag (for example `v1.1.0`) and upload the APK as a release asset.

The app compares the release tag with its `versionName`, downloads the APK, and hands it to the system installer.

### Privacy

- Dictionary files never leave the device.
- Online TTS sends only the text to be spoken to the selected provider (Microsoft or Baidu).
- No analytics, ads, or tracking SDKs.

### License

[GNU General Public License v3.0](LICENSE) (GPL-3.0)

Copyright (C) 2026 Sisypheans

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. This program is distributed in the hope that it will be useful, but **WITHOUT ANY WARRANTY**; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See [LICENSE](LICENSE) for details.
