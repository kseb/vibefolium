import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createPublicKey, verify } from 'node:crypto';
import { createOidcProvider, issuer, callback, clientId, clientSecret, directoryKey, subjects } from './oidc-provider.mjs';

async function fixture(t) {
  let time = Date.now();
  const server = createOidcProvider({ now: () => time });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => new Promise(resolve => server.close(resolve)));
  const base = `http://127.0.0.1:${server.address().port}`;
  const request = (path, options) => fetch(`${base}${path}`, { redirect: 'manual', ...options });
  const authorize = async (user = 'alice', overrides = {}) => {
    const p = new URLSearchParams({ client_id: clientId, redirect_uri: callback, response_type: 'code', scope: 'openid profile email', state: 'state-value', nonce: 'nonce-value', ...overrides });
    const response = await request(`/authorize?${p}`);
    if (response.status !== 200) return { response };
    const html = await response.text();
    const interaction = html.match(/name="interaction" value="([^"]+)"/)[1];
    const chosen = await request('/choose', { method: 'POST', body: new URLSearchParams({ interaction, user }) });
    return { response: chosen, code: new URL(chosen.headers.get('location')).searchParams.get('code') };
  };
  const exchange = (code, overrides = {}, auth = `${clientId}:${clientSecret}`) => request('/token', {
    method: 'POST', headers: { Authorization: `Basic ${Buffer.from(auth).toString('base64')}` },
    body: new URLSearchParams({ code, grant_type: 'authorization_code', redirect_uri: callback, ...overrides }),
  });
  return { request, authorize, exchange, advance: ms => { time += ms; } };
}
test('discovery, signed token, nonce, userinfo and both users', async t => {
  const f = await fixture(t);
  assert.equal((await (await f.request('/.well-known/openid-configuration')).json()).issuer, issuer);
  const keys = await (await f.request('/jwks')).json();
  for (const user of ['alice', 'bob']) {
    const { response, code } = await f.authorize(user);
    assert.equal(new URL(response.headers.get('location')).searchParams.get('state'), 'state-value');
    const result = await (await f.exchange(code)).json();
    const [header, payload, signature] = result.id_token.split('.');
    assert.equal(JSON.parse(Buffer.from(header, 'base64url')).kid, keys.keys[0].kid);
    assert.ok(verify('RSA-SHA256', Buffer.from(`${header}.${payload}`), createPublicKey({ key: keys.keys[0], format: 'jwk' }), Buffer.from(signature, 'base64url')));
    const claims = JSON.parse(Buffer.from(payload, 'base64url'));
    assert.equal(claims.sub, subjects[user]); assert.equal(claims.nonce, 'nonce-value'); assert.equal(claims.aud, clientId);
    assert.equal((await (await f.request('/userinfo', { headers: { Authorization: `Bearer ${result.access_token}` } })).json()).sub, subjects[user]);
    assert.equal((await f.exchange(code)).status, 400);
  }
});
test('the Pocket ID directory uses the same subjects and requires its API key', async t => {
  const f = await fixture(t);
  const path = `/api/oidc/clients/${clientId}`;
  const headers = { 'X-API-KEY': directoryKey };
  assert.equal((await f.request(path)).status, 401);
  const client = await (await f.request(path, { headers })).json();
  assert.equal(client.isGroupRestricted, true);
  for (const id of Object.values(subjects)) {
    const member = await (await f.request(`/api/users/${id}`, { headers })).json();
    assert.equal(member.id, id);
    assert.equal(member.disabled, false);
    assert.deepEqual(member.userGroups, client.allowedUserGroups);
  }
});
test('rejects foreign redirects and clients, expired codes and access tokens', async t => {
  const f = await fixture(t);
  assert.equal((await f.authorize('alice', { redirect_uri: 'https://example.test/callback' })).response.status, 400);
  assert.equal((await f.authorize('alice', { client_id: 'other' })).response.status, 400);
  const { code } = await f.authorize();
  assert.equal((await f.exchange(code, {}, 'wrong:secret')).status, 401);
  assert.equal((await f.exchange(code, { redirect_uri: 'https://example.test/callback' })).status, 400);
  f.advance(61_000);
  assert.equal((await f.exchange(code)).status, 400);
  const valid = await f.authorize();
  const tokens = await (await f.exchange(valid.code)).json();
  f.advance(301_000);
  assert.equal((await f.request('/userinfo', { headers: { Authorization: `Bearer ${tokens.access_token}` } })).status, 401);
});

test('ends only the matching session and redirects to the registered logout callback', async t => {
  const f = await fixture(t);
  const { code } = await f.authorize();
  const tokens = await (await f.exchange(code)).json();
  const logoutCallback = new URL('/login', callback).href;
  const logout = (target) => f.request('/end-session', {
    method: 'POST',
    body: new URLSearchParams({ id_token_hint: tokens.id_token, post_logout_redirect_uri: target }),
  });
  const userinfo = () => f.request('/userinfo', { headers: { Authorization: `Bearer ${tokens.access_token}` } });
  assert.equal((await logout('https://unregistered.example.test/login')).status, 400);
  assert.equal((await userinfo()).status, 200);
  const response = await logout(logoutCallback);
  assert.equal(response.status, 302);
  assert.equal(response.headers.get('location'), logoutCallback);
  assert.equal((await userinfo()).status, 401);
});
