import { defineConfig, loadEnv, type Plugin, type ProxyOptions } from 'vite';
import react from '@vitejs/plugin-react';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

/** Production HTML loads config.js and assets from the mount path chosen at container start. */
const placeholders: Plugin = {
  name: 'duofolk-base-path-placeholders',
  transformIndexHtml: {
    order: 'post',
    handler: (html) =>
      html
        .replace('src="/config.js"', 'src="__DUOFOLK_BASE_PATH__/config.js"')
        .replaceAll('="./assets/', '="__DUOFOLK_BASE_PATH__/assets/'),
  },
};

// Class names in *.module.css are used as camelCase properties: `styles.roomHeader`.
const css = { modules: { localsConvention: 'camelCaseOnly' as const } };

export default defineConfig(({ command }) => {
  const build = {
    target: ['chrome120', 'edge120', 'firefox121', 'safari17'],
    manifest: true,
  };
  // Production builds read no settings: containers render config.js at start-up
  // (web/docker/runtime.mjs).
  if (command === 'build') return { plugins: [react(), placeholders], base: './', build, css };
  // The development and preview servers read .env.development, overridden by the environment.
  const env = { ...loadEnv('development', process.cwd(), 'DUOFOLK_'), ...process.env };
  const setting = (name: string) => {
    const value = env[name];
    if (value === undefined || value === '')
      throw new Error(`${name} is not set; see web/.env.development`);
    return value;
  };
  const basePath = setting('DUOFOLK_BASE_PATH').replace(/\/$/, '');
  if (basePath && !/^(?:\/[a-zA-Z0-9_-]+)+\/?$/.test(basePath))
    throw new Error('Invalid DUOFOLK_BASE_PATH');
  const target = new URL(setting('DUOFOLK_GATEWAY_URL'));
  const backendPrefix = target.pathname.replace(/\/$/, '');
  const proxy: ProxyOptions = {
    target: target.origin,
    changeOrigin: true,
    ws: true,
    cookiePathRewrite: { '*': basePath || '/' },
    rewrite: (path) => backendPrefix + path.slice(basePath.length),
    configure(server) {
      const origin = env.DUOFOLK_GATEWAY_ORIGIN ?? target.origin;
      const rewriteOrigin = (
        outgoing: import('node:http').ClientRequest,
        incoming: import('node:http').IncomingMessage,
      ) => {
        // Only the local frontend origin is translated. Foreign origins still reach the gateway's CSRF check.
        if (incoming.headers.origin === `http://${incoming.headers.host}`)
          outgoing.setHeader('Origin', origin);
      };
      server.on('proxyReq', rewriteOrigin);
      server.on('proxyReqWs', rewriteOrigin);
    },
  };
  const configScript = `window.__DUOFOLK_CONFIG__ = ${JSON.stringify({ basePath, apiBaseUrl: basePath, fileProxyBaseUrl: env.DUOFOLK_FILE_BASE_URL ?? target.href.replace(/\/$/, ''), wsBaseUrl: '', displayTimeZone: setting('DUOFOLK_DISPLAY_TIME_ZONE'), registrationMode: setting('DUOFOLK_REGISTRATION_MODE'), version: setting('DUOFOLK_VERSION') })};`;
  const runtime: Plugin = {
    name: 'duofolk-runtime-config',
    configureServer(server) {
      server.middlewares.use((req, res, next) => {
        if (req.url?.split('?')[0] !== `${basePath}/config.js`) return next();
        res.setHeader('Content-Type', 'text/javascript; charset=utf-8');
        res.setHeader('Cache-Control', 'no-store');
        res.end(configScript);
      });
    },
    configurePreviewServer(server) {
      server.middlewares.use((req, res, next) => {
        const path = req.url?.split('?')[0] ?? '';
        if (path === `${basePath}/config.js`) {
          res.setHeader('Content-Type', 'text/javascript; charset=utf-8');
          res.setHeader('Cache-Control', 'no-store');
          res.end(configScript);
          return;
        }
        if (
          !path.startsWith(basePath + '/') ||
          /\/(api|ws|files|assets)(\/|$)/.test(path.slice(basePath.length)) ||
          /\.[a-z0-9]+$/i.test(path)
        )
          return next();
        void readFile(resolve(server.config.root, 'dist/index.html'), 'utf8')
          .then((html) => {
            res.setHeader('Content-Type', 'text/html; charset=utf-8');
            res.setHeader('Cache-Control', 'no-store');
            res.end(html.replaceAll('__DUOFOLK_BASE_PATH__', basePath));
          })
          .catch(next);
      });
    },
  };
  return {
    plugins: [react(), runtime],
    css,
    base: `${basePath}/`,
    server: {
      host: '127.0.0.1',
      strictPort: true,
      proxy: {
        [`${basePath}/api`]: proxy,
        [`${basePath}/ws`]: proxy,
        [`${basePath}/files`]: proxy,
      },
    },
    preview: {
      host: '127.0.0.1',
      strictPort: true,
      proxy: {
        [`${basePath}/api`]: proxy,
        [`${basePath}/ws`]: proxy,
        [`${basePath}/files`]: proxy,
      },
    },
    build,
  };
});
