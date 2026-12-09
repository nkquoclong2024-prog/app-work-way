# Multi-module Node.js runtime container for Wordway Modular Monolith (ADR-0001).
# Set WORDWAY_MODULE=cloud | moments | admin-web at runtime.
FROM node:26-slim AS base

RUN apt-get update \
  && apt-get install -y --no-install-recommends curl ca-certificates \
  && rm -rf /var/lib/apt/lists/*

ENV XDG_DATA_HOME="/usr/local/share"
ENV PNPM_HOME="/usr/local/share/pnpm"
ENV PATH="$PNPM_HOME/bin:$PNPM_HOME:$PATH"

WORKDIR /app
COPY server/package.json ./server/package.json

RUN PNPM_MAJOR="$(node -p "require('./server/package.json').packageManager.split('@')[1].split('.')[0]")" \
  && curl -fsSL https://get.pnpm.io/install.sh | env XDG_DATA_HOME="$XDG_DATA_HOME" PNPM_VERSION="latest-$PNPM_MAJOR" sh - \
  && pnpm --version

FROM base AS deps

COPY server/package.json server/pnpm-lock.yaml server/pnpm-workspace.yaml ./server/
COPY server/packages/admin-web/package.json ./server/packages/admin-web/package.json
COPY server/packages/cloud/package.json ./server/packages/cloud/package.json
COPY server/packages/contracts/package.json ./server/packages/contracts/package.json
COPY server/packages/moments/package.json ./server/packages/moments/package.json
COPY server/packages/server-auth/package.json ./server/packages/server-auth/package.json

RUN pnpm --dir server install --frozen-lockfile --prod

FROM node:26-slim AS runner

WORKDIR /app

RUN groupadd --system --gid 1001 wordway \
  && useradd --system --uid 1001 --gid wordway --home-dir /home/wordway --create-home wordway

ENV XDG_DATA_HOME="/usr/local/share"
ENV PNPM_HOME="/usr/local/share/pnpm"
ENV PATH="$PNPM_HOME/bin:$PNPM_HOME:$PATH"
ENV NODE_ENV=production
ENV WORDWAY_MODULE=cloud
ENV PORT=8081

COPY --from=base --chown=wordway:wordway /usr/local/share/pnpm /usr/local/share/pnpm
COPY --from=deps --chown=wordway:wordway /app/server ./server
COPY --chown=wordway:wordway server/migrations ./server/migrations
COPY --chown=wordway:wordway server/packages/admin-web/src ./server/packages/admin-web/src
COPY --chown=wordway:wordway server/packages/cloud/src ./server/packages/cloud/src
COPY --chown=wordway:wordway server/packages/contracts/src ./server/packages/contracts/src
COPY --chown=wordway:wordway server/packages/moments/src ./server/packages/moments/src
COPY --chown=wordway:wordway server/packages/server-auth/src ./server/packages/server-auth/src
COPY --chown=wordway:wordway contracts ./contracts
COPY --chown=wordway:wordway --chmod=755 infra/docker/server-entrypoint.sh ./infra/docker/server-entrypoint.sh

USER wordway

EXPOSE 8081 8082 8083

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD ["node", "-e", "fetch('http://127.0.0.1:' + (process.env.PORT || '8081') + '/healthz').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"]

CMD ["/app/infra/docker/server-entrypoint.sh"]
