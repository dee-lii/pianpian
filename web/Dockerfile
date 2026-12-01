# 支持按需替换为国内 Docker 镜像加速地址，例如：
# docker compose build --build-arg NODE_IMAGE=docker.m.daocloud.io/library/node:22-alpine
ARG NODE_IMAGE=node:22-alpine

# ==================== Stage 1: 构建前后端产物 ====================
FROM ${NODE_IMAGE} AS builder
WORKDIR /app

# 中国大陆 npm / pnpm 镜像源（可通过 --build-arg NPM_REGISTRY=... 覆盖）
ARG NPM_REGISTRY=https://registry.npmmirror.com
ENV NPM_CONFIG_REGISTRY=${NPM_REGISTRY}

# 不使用易在国内卡死的 corepack 在线拉取，直接从国内 npm 镜像安装 pnpm
RUN npm install -g pnpm@10 --registry=${NPM_REGISTRY}

COPY package.json pnpm-lock.yaml* ./
RUN pnpm install --frozen-lockfile --registry=${NPM_REGISTRY} || pnpm install --registry=${NPM_REGISTRY}

COPY . .
# 编译前端静态资源 (dist/) 与后端纯原生 ESM JS (dist-server/)，并裁剪开发依赖
RUN pnpm build \
    && pnpm exec tsc -p tsconfig.server.json \
    && pnpm prune --prod

# ==================== Stage 2: 轻量生产运行环境 ====================
FROM ${NODE_IMAGE} AS runner
WORKDIR /app

# 中国大陆 Alpine apk 软件源（阿里云镜像，秒装 ffmpeg 与时区包）
ARG APK_MIRROR=mirrors.aliyun.com
RUN sed -i "s/dl-cdn.alpinelinux.org/${APK_MIRROR}/g" /etc/apk/repositories \
    && apk add --no-cache ffmpeg tzdata ca-certificates \
    && cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime \
    && echo "Asia/Shanghai" > /etc/timezone

ENV NODE_ENV=production
ENV TZ=Asia/Shanghai
ENV PORT=3880

# 直接复用已裁剪好的生产依赖与编译产物，无需二次联网安装
COPY --from=builder /app/package.json ./package.json
COPY --from=builder /app/node_modules ./node_modules
COPY --from=builder /app/dist ./dist
COPY --from=builder /app/dist-server ./dist-server

RUN mkdir -p /app/data
VOLUME ["/app/data"]
EXPOSE 3880

CMD ["node", "dist-server/index.js"]
