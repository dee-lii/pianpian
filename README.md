# PianPian (Android & Self-Hosted Web / PWA)

暗色影院风多源流媒体浏览、播放与多线程离线缓存工具，同时提供 **Android 原生客户端（Jetpack Compose + Media3 ExoPlayer）** 与 **自托管单容器 Web / PWA 端（Node 22 + Hono + React 19 + hls.js）**，双端支持收藏、观看历史、秒级播放进度双向同步及 NAS 远程推送下载。

---

## 目录结构

```text
├── app/                  # Android 客户端 UI、ExoPlayer 播放器、多线程下载器与前台保活服务
├── data/                 # Android 核心数据层（多源解析器、HTTP/SOCKS5 代理、Cookie 与无码站域名自动发现）
└── web/                  # 自托管单容器 Web / PWA 应用（Hono API + 防盗链媒体反代 + 多线程解密封装 MP4 + React 前端）
```

---

## 核心特性

- **多站点聚合与域名发现**
  - 内置 4 个站点解析与四站并发聚合搜索，支持无码站三级跳转最新域名自动发现与远程备用线路配置。
- **沉浸式播放器 & 长按倍速调速**
  - **长按画面（或 Web 端按住键盘 `→` 键）触发 `2.0x` 倍速快进，按住左右滑动实时在 `1.5x / 2.0x / 2.5x / 3.0x` 间无级切速**，松手立即恢复原速。
  - 支持双击快退/快进 10 秒、多清晰度无感切线、秒级断点续播记忆、在线字幕自动转换（SRT → WebVTT），以及一键拉起外部播放器（IINA / Infuse / VidHub / SenPlayer / VLC / MX Player / mpv / nPlayer / 自定义 URL Scheme）。
- **多线程断点续传离线下载 & 番号规范命名**
  - 支持自定义**单任务并发连接线程数（`4 / 8 / 16 / 32`）**与**同时下载任务上限（`1 / 2 / 3 / 5`）**。
  - 原生支持 HLS 分片并发拉取、AES-128-CBC 自动解密、MP4 直链 `Range` 分块并发下载；支持随时暂停、断网恢复与防盗链过期自动刷新续传。
  - 下载完成后自动提取标准番号保存（如 `STAR-842.mp4`），杜绝乱码文件名：
    - **Web / NAS 端**：自动通过 FFmpeg 无损秒封装 `.mp4`，并同目录生成标准 Jellyfin / Emby / Infuse 兼容的同名 `.nfo` 元数据与 `-poster.jpg` 封面海报。
    - **Android 端**：内置前台通知栏进度保活防锁屏断流，完成后自动同步至系统公共目录 `Download/INSAV/`。
- **双端协同与网络代理**
  - Android 与 Web 端均支持独立配置 HTTP / SOCKS5 出站代理（含连通延迟测试与热切换）。
  - Android 端可连接自建 Web 服务端，一键双向合并同步收藏夹与观看秒数，或将影片直接推送给家里 NAS / Docker 后台下载。

---

## 快速开始

### 1. Web / Docker 自托管部署（已适配中国大陆镜像源）

```bash
cd web
docker compose up -d --build
```

启动后浏览器访问 `http://<服务器IP>:3880`（手机 Safari / Chrome 可添加到主屏幕作为全屏 PWA 使用）。本地开发运行说明详见 [web/README.md](./web/README.md)。

### 2. Android 客户端编译

环境要求：JDK 17+、Android SDK（API 35）。工程已预置阿里云国内 Maven 镜像：

```bash
# 运行单元测试
./gradlew :data:testDebugUnitTest

# 编译 Debug 安装包
./gradlew :app:assembleDebug

# 编译 R8 混淆瘦身 Release 安装包
./gradlew :app:assembleRelease
```
