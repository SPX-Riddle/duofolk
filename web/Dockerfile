# syntax=docker/dockerfile:1
# Builds the web image: the browser client, plus connector downloads signed with this instance's key.
# Run from the repository root:
#   docker build -f web/Dockerfile \
#     --build-context keys=<directory with public.json> \
#     --secret id=connector_signing_key,src=<Ed25519 private key file> .
ARG VERSION=0.0.1
# Package mirrors for networks that cannot reach the defaults; empty values use the defaults.
ARG GOPROXY=
ARG NPM_CONFIG_REGISTRY=https://registry.npmjs.org/

# Native build stage: tools/release cross-compiles every connector platform anyway.
FROM --platform=$BUILDPLATFORM golang:1.25-alpine@sha256:1ae0735f00daffa3aaf1363a5184c0d2dc55c78e3db4ec70241cdac97bf84b59 AS connector
WORKDIR /src/connector
ARG GOPROXY
COPY connector/go.mod connector/go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY connector ./
COPY --from=keys public.json /keys/public.json
ARG VERSION
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    go run ./tools/release --version "$VERSION" --keys /keys/public.json --out /artifacts

FROM node:24-alpine@sha256:8a32c8cf649a49915a66e81e7a609223c708d0adabf288ee3f4077d765542f85 AS build
WORKDIR /src
ARG NPM_CONFIG_REGISTRY
RUN npm install -g pnpm@11.25.0
COPY web/package.json web/pnpm-lock.yaml web/pnpm-workspace.yaml ./web/
# pnpm 11 ignores npm_config_* variables, so the registry is passed explicitly.
RUN --mount=type=cache,target=/root/.local/share/pnpm/store \
    pnpm -C web install --frozen-lockfile --config.registry="$NPM_CONFIG_REGISTRY"
COPY web web
RUN pnpm -C web build
COPY skill skill
COPY --from=connector /artifacts /artifacts
COPY --from=keys public.json /keys/public.json
ARG VERSION
RUN --mount=type=secret,id=connector_signing_key,required=true \
    mkdir -p /out && node web/docker/release.mjs --version "$VERSION" --artifacts /artifacts --skill skill \
      --keys /keys/public.json --private-key /run/secrets/connector_signing_key --out /out/connector \
    && mv /out/connector/version web/dist/version

FROM nginxinc/nginx-unprivileged:1.31-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e
ARG VERSION
LABEL org.opencontainers.image.title="duofolk-web" org.opencontainers.image.version=$VERSION
# The entrypoint renders the runtime configuration with Node before nginx starts.
COPY --from=build /usr/local/bin/node /usr/local/bin/node
COPY --from=build /usr/lib/libstdc++.so.6* /usr/lib/
COPY --from=build /usr/lib/libgcc_s.so.1 /usr/lib/
COPY --from=build /src/web/dist /opt/web/
COPY --from=build /out/connector /opt/web/connector/
COPY web/docker/runtime.mjs web/docker/installers.mjs /opt/duofolk/web/docker/
COPY connector/install /opt/duofolk/connector/install/
COPY web/docker/nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --chmod=755 web/docker/entrypoint.sh /opt/duofolk/entrypoint.sh
USER 101:101
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --retries=20 CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8080/healthz"]
ENTRYPOINT ["/opt/duofolk/entrypoint.sh"]
CMD ["nginx", "-g", "daemon off;"]
