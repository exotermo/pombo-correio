# Base images are pinned by digest. Refresh with: docker pull <tag> && docker image inspect <tag> --format '{{index .RepoDigests 0}}'
FROM node:20-alpine@sha256:fb4cd12c85ee03686f6af5362a0b0d56d50c58a04632e6c0fb8363f609372293 AS build
WORKDIR /workspace
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
ARG VITE_MESSAGING_CORE_URL=http://127.0.0.1:8090
ENV VITE_MESSAGING_CORE_URL=${VITE_MESSAGING_CORE_URL}
RUN npm run build
# The browser may only talk to itself and to the configured API origin (Content-Security-Policy connect-src).
RUN sed "s|__CORE_URL__|${VITE_MESSAGING_CORE_URL}|g" nginx.conf > /workspace/nginx.rendered.conf

# Unprivileged nginx: runs as uid 101 and listens on 8080, so no root and no extra capabilities are needed.
FROM nginxinc/nginx-unprivileged:1.27-alpine@sha256:65e3e85dbaed8ba248841d9d58a899b6197106c23cb0ff1a132b7bfe0547e4c0
ARG VERSION=dev
LABEL org.opencontainers.image.title="messager-dashboard" org.opencontainers.image.version="${VERSION}"
COPY --from=build /workspace/dist /usr/share/nginx/html
COPY --from=build /workspace/nginx.rendered.conf /etc/nginx/conf.d/default.conf
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --start-period=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/healthz | grep -q ok || exit 1
