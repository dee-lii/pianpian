# INSAV Web / PWA（自托管单容器版）

将 Android 版已验证的四站解析、防盗链媒体反代与长按倍速播放器，迁移为一个轻量的自托管 Web / PWA 应用，支持电脑、iPhone / iPad、Android 手机浏览器直接使用。

## 核心特性

- **四站 + 聚合搜索**：SupJav（`HelvidPlayer`）、GetAV（RSC 解析 + AES-128 `.woff2` 分片兼容）、JavHD、Perverzija（`XtremeStreamPlayer` / 嵌入回落），支持四站并发聚合搜索。
- **防盗链媒体反代**：内置 `/proxy/img`、`/proxy/hls`、`/proxy/seg`、`/proxy/sub`，自动补全 `Referer` / `Sec-Fetch-*`，重写 M3U8 密钥与分片地址，支持 Range 206 拖拽和迅雷在线字幕（SRT 自动转 WebVTT）。
- **长按倍速播放器**：
  - 桌面 / Android 使用 `hls.js`，iOS Safari 自动走原生 HLS。
  - **长按画面（或按住键盘 `→` 键）触发 2.0x 倍速快进，按住同时左右滑动可实时切换 `1.5x / 2.0x / 2.5x / 3.0x`**，松手立即恢复。
  - 支持双击左右快进/后退 10 秒、双击中间暂停、线路切换、断点续播、画中画、外部播放器一键拉起（IINA / Infuse / VidHub / SenPlayer / VLC / nPlayer / MX Player / 自定义 Scheme）。
- **离线缓存与 MP4 下载**：支持在详情页或播放界面一键缓存影片；服务端后台 8 路并发下载 HLS 分片、自动解密 AES-128 并通过 FFmpeg 无损秒封装为标准 `.mp4`，支持网页端零缓冲离线播放，也可一键将 `.mp4` 保存到手机或电脑本地。
- **多端同步与隐私保护**：收藏、观看历史、播放进度、搜索历史与离线下载持久化到服务端 `data/` 目录；支持服务端 HTTP / SOCKS5 出站代理热切换与测速；支持 PIN 隐私访问锁与无码站三级域名自动发现。

## 快速开始

### 1. 本地开发 / 运行（推荐 Node 22 + pnpm）

```bash
cd web
pnpm install

# 开发模式（前端 Vite 5173 + 后端 Hono 3880）
pnpm dev

# 生产模式（构建前端并由单进程 Hono 托管）
pnpm build
pnpm start
```

打开浏览器访问 `http://localhost:3880`。

### 2. 局域网手机访问 & PWA 安装

- 确保手机与运行服务的电脑/NAS 在同一局域网，访问 `http://<本机局域网IP>:3880`。
- **iOS Safari**：点击底部“分享”按钮 → 选择「添加到主屏幕」，即可以全屏 App 形态使用。
- **Android Chrome / Edge**：点击右上角菜单 →「安装应用」或「添加到主屏幕」。

### 3. Docker Compose 一键部署（已适配中国大陆网络）

`Dockerfile` 已内置国内加速源（淘宝 `npmmirror` + 阿里云 Alpine `apk` 源 + `Asia/Shanghai` 时区）：

```bash
cd web
docker compose up -d --build
```

> 若宿主机未配置 Docker Hub 镜像加速器导致拉取 `node:22-alpine` 超时，可直接取消 `docker-compose.yml` 中 `NODE_IMAGE: docker.m.daocloud.io/library/node:22-alpine` 的注释，或执行：
> `docker compose build --build-arg NODE_IMAGE=docker.m.daocloud.io/library/node:22-alpine && docker compose up -d`

数据目录 `./data` 会挂载到容器 `/app/data`，重启或更新镜像不会丢失收藏、历史、离线视频和代理配置。
