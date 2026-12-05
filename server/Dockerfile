# Multi-module Node.js runtime container for Wordway Modular Monolith (ADR-0001).
# Set WORDWAY_MODULE=cloud | moments | admin-web at runtime.
FROM node:22-slim AS runtime

WORKDIR /app
RUN corepack enable && corepack prepare pnpm@12.14.0 --activate

COPY server/package.json server/pnpm-lock.yaml server/pnpm-workspace.yaml ./server/
COPY server/migrations ./server/migrations
COPY server/packages ./server/packages
COPY contracts ./contracts

RUN pnpm --dir server install --frozen-lockfile --prod

ENV NODE_ENV=production
ENV WORDWAY_MODULE=cloud
ENV PORT=8081

EXPOSE 8081 8082 8083

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD node -e "fetch('http://127.0.0.1:' + (process.env.PORT || '8081') + '/healthz').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"

CMD ["sh", "-c", "pnpm --dir /app/server exec tsx /app/server/packages/${WORDWAY_MODULE}/src/main.ts"]
