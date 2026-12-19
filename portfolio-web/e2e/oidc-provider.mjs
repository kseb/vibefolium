import { createServer } from 'node:http';
import { generateKeyPairSync, randomBytes, createSign, timingSafeEqual } from 'node:crypto';
import { fileURLToPath } from 'node:url';

export const issuer = 'http://localhost:11411';
export const callback = 'http://127.0.0.1:14200/login/oauth2/code/pocket-id';
export const clientId = 'portfolio-e2e';
export const clientSecret = 'local-test-only';
export const directoryKey = 'local-directory-test-only';
export const subjects = {
  alice: '1a111111-1111-4111-8111-111111111111',
  bob: '2b222222-2222-4222-8222-222222222222',
};
const group = { id: 'portfolio-test-group' };
const users = {
  alice: { sub: subjects.alice, name: 'Test Alice', email: 'alice@example.test', email_verified: true },
  bob: { sub: subjects.bob, name: 'Test Bob', email: 'bob@example.test', email_verified: true },
};
const token = () => randomBytes(32).toString('base64url');
const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url');
const escape = value => value.replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);

// Test tooling only. This server is never imported by the Angular application.
export function createOidcProvider({ now = () => Date.now(), callbackUrl = callback } = {}) {
  const frontend = new URL(callbackUrl);
  const logoutCallback = new URL('/login', frontend).href;
  const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const jwk = { ...publicKey.export({ format: 'jwk' }), kid: token(), use: 'sig', alg: 'RS256' };
  const codes = new Map();
  const accessTokens = new Map();
  const interactions = new Map();
  function prune() {
    for (const map of [codes, accessTokens, interactions])
      for (const [key, entry] of map) if (entry.expires <= now()) map.delete(key);
  }
  const server = createServer(async (req, res) => {
    prune();
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('Content-Security-Policy', `default-src 'none'; style-src 'unsafe-inline'; form-action 'self' ${frontend.origin}; frame-ancestors 'none'`);
    const json = (status, value) => { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(value)); };
    const redirect = url => { res.writeHead(302, { Location: url }); res.end(); };
    try {
      const url = new URL(req.url, issuer);
      if (req.method === 'GET' && url.pathname.startsWith('/api/')) {
        if (req.headers['x-api-key'] !== directoryKey) return json(401, { code: 'unauthorized' });
        if (url.pathname === `/api/oidc/clients/${clientId}`) {
          return json(200, { id: clientId, isGroupRestricted: true, allowedUserGroups: [group] });
        }
        if (url.pathname.startsWith('/api/users/')) {
          const id = url.pathname.split('/').at(-1);
          const user = Object.values(users).find(candidate => candidate.sub === id);
          return user ? json(200, { id, disabled: false, userGroups: [group] }) : json(404, { code: 'user_not_found' });
        }
      }
      if (req.method === 'GET' && url.pathname === '/.well-known/openid-configuration') return json(200, {
        issuer, authorization_endpoint: `${issuer}/authorize`, token_endpoint: `${issuer}/token`,
        jwks_uri: `${issuer}/jwks`, userinfo_endpoint: `${issuer}/userinfo`,
        end_session_endpoint: `${issuer}/end-session`,
        response_types_supported: ['code'], grant_types_supported: ['authorization_code'],
        subject_types_supported: ['public'], id_token_signing_alg_values_supported: ['RS256'],
        token_endpoint_auth_methods_supported: ['client_secret_basic'], scopes_supported: ['openid', 'profile', 'email'],
      });
      if (req.method === 'GET' && url.pathname === '/jwks') return json(200, { keys: [jwk] });
      if (req.method === 'GET' && url.pathname === '/authorize') {
        const p = url.searchParams;
        if (p.get('client_id') !== clientId || p.get('redirect_uri') !== callbackUrl || p.get('response_type') !== 'code'
            || !p.get('state') || !p.get('scope')?.split(' ').includes('openid')) return json(400, { error: 'invalid_request' });
        const interaction = token();
        interactions.set(interaction, { state: p.get('state'), nonce: p.get('nonce'), expires: now() + 300_000 });
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        return res.end(`<!doctype html><html lang="en"><meta name="viewport" content="width=device-width"><title>LOCAL TEST ONLY · Portfolio</title>
          <style>body{font:18px system-ui;max-width:36rem;margin:10vh auto;padding:24px;background:#f7f8fa;color:#25313d}main{padding:32px;background:white;border:3px solid #b16a00;border-radius:12px}button{display:block;width:100%;padding:16px;margin-top:16px;font:inherit;cursor:pointer}a{display:block;margin-top:24px}</style>
          <main><p>LOCAL TEST ONLY — SYNTHETIC DATA</p><h1>Choose test user</h1><p>This isolated environment does not use Pocket ID or passkeys.</p>
          <form action="/choose" method="post"><input type="hidden" name="interaction" value="${escape(interaction)}">
          <button name="user" value="alice">Test Alice</button><button name="user" value="bob">Test Bob</button></form><a href="${escape(new URL('/login', frontend).href)}">Cancel</a></main></html>`);
      }
      if (req.method === 'POST' && ['/choose', '/token', '/end-session'].includes(url.pathname)) {
        let body = '';
        for await (const chunk of req) { body += chunk; if (body.length > 8192) return json(413, { error: 'request_too_large' }); }
        const p = new URLSearchParams(body);
        if (url.pathname === '/end-session') {
          const session = [...accessTokens].find(([, entry]) => entry.idToken === p.get('id_token_hint'));
          if (!session || p.get('post_logout_redirect_uri') !== logoutCallback)
            return json(400, { error: 'invalid_request' });
          accessTokens.delete(session[0]);
          return redirect(logoutCallback);
        }
        if (url.pathname === '/choose') {
          const interaction = interactions.get(p.get('interaction'));
          if (!interaction || !Object.hasOwn(users, p.get('user'))) return json(400, { error: 'invalid_request' });
          interactions.delete(p.get('interaction'));
          const code = token();
          codes.set(code, { ...interaction, user: users[p.get('user')], expires: now() + 60_000 });
          const destination = new URL(callbackUrl);
          destination.searchParams.set('code', code); destination.searchParams.set('state', interaction.state);
          return redirect(destination.href);
        }
        const expected = Buffer.from(`Basic ${Buffer.from(`${clientId}:${clientSecret}`).toString('base64')}`);
        const supplied = Buffer.from(req.headers.authorization ?? '');
        if (expected.length !== supplied.length || !timingSafeEqual(expected, supplied)) return json(401, { error: 'invalid_client' });
        const entry = codes.get(p.get('code'));
        if (!entry || p.get('grant_type') !== 'authorization_code' || p.get('redirect_uri') !== callbackUrl) return json(400, { error: 'invalid_grant' });
        codes.delete(p.get('code'));
        const seconds = Math.floor(now() / 1000);
        const claims = { ...entry.user, iss: issuer, aud: clientId, iat: seconds, exp: seconds + 300, ...(entry.nonce ? { nonce: entry.nonce } : {}) };
        const signingInput = `${encode({ alg: 'RS256', kid: jwk.kid, typ: 'JWT' })}.${encode(claims)}`;
        const signer = createSign('RSA-SHA256'); signer.update(signingInput);
        const idToken = `${signingInput}.${signer.sign(privateKey, 'base64url')}`;
        const accessToken = token();
        accessTokens.set(accessToken, { idToken, user: entry.user, expires: now() + 300_000 });
        return json(200, { access_token: accessToken, token_type: 'Bearer', expires_in: 300,
          scope: 'openid profile email', id_token: idToken });
      }
      if (req.method === 'GET' && url.pathname === '/userinfo') {
        const entry = accessTokens.get((req.headers.authorization ?? '').replace(/^Bearer /, ''));
        return entry ? json(200, entry.user) : json(401, { error: 'invalid_token' });
      }
      return json(404, { error: 'not_found' });
    } catch { return json(400, { error: 'invalid_request' }); }
  });
  return server;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  createOidcProvider().listen(11411, '127.0.0.1', () => console.log(`LOCAL TEST ONLY OIDC provider: ${issuer}`));
}
