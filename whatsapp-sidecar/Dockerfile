FROM node:20-alpine@sha256:fb4cd12c85ee03686f6af5362a0b0d56d50c58a04632e6c0fb8363f609372293 AS build
WORKDIR /workspace
COPY package.json package-lock.json* ./
RUN if [ -f package-lock.json ]; then npm ci; else npm install; fi
COPY tsconfig.json ./
COPY src src
RUN npm run build && npm prune --omit=dev

FROM node:20-alpine@sha256:fb4cd12c85ee03686f6af5362a0b0d56d50c58a04632e6c0fb8363f609372293
ARG VERSION=dev
LABEL org.opencontainers.image.title="whatsapp-sidecar" org.opencontainers.image.version="${VERSION}"
RUN addgroup -S -g 10001 sidecar && adduser -S -u 10001 -G sidecar sidecar
WORKDIR /app
COPY --from=build /workspace/package.json ./
COPY --from=build /workspace/node_modules ./node_modules
COPY --from=build /workspace/dist ./dist
RUN mkdir -p /app/sessions && chown -R sidecar:sidecar /app
USER 10001:10001
EXPOSE 8091
ENV NODE_ENV=production
HEALTHCHECK --interval=15s --timeout=5s --start-period=15s --retries=5 \
  CMD wget -qO- http://127.0.0.1:8091/health | grep -q 'UP' || exit 1
ENTRYPOINT ["node", "dist/index.js"]
