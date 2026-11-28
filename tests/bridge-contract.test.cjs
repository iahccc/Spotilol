const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const { extractInjection, readInjectionSource } = require('./helpers.cjs');

function setupClassicBridge() {
  const requests = [];
  const cancelled = [];
  const AndBridge = {
    nFetchAsync: (id, url, opts) => requests.push({ id, url, opts: JSON.parse(opts) }),
    cancelFetch: (id) => cancelled.push(id),
  };
  const window = { AndBridge };
  const context = vm.createContext({
    window, AndBridge, Request, Headers, Response, AbortController,
    DOMException, Uint8Array, atob, TextEncoder,
    setTimeout, clearTimeout, Date, Promise, JSON,
  });
  vm.runInContext(extractInjection('ClassicBridge.kt'), context);
  return { window, requests, cancelled };
}

test('native fetch returns immediately and resolves to a cloneable Response with url', async () => {
  const { window, requests } = setupClassicBridge();
  const promise = window.mngFetch('https://gew4-spclient.spotify.com/connect-state', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: '{"command":{}}',
  });
  assert.equal(requests.length, 1);
  assert.equal(requests[0].opts.method, 'POST');
  assert.equal(requests[0].opts.body, '{"command":{}}');

  window.__splNativeFetchDone(
    requests[0].id,
    JSON.stringify({ status: 200, body: '{"ok":true}', headers: { 'content-type': 'application/json' } })
  );
  const response = await promise;
  assert.equal(response.ok, true);
  assert.equal(response.url, 'https://gew4-spclient.spotify.com/connect-state');
  const copy = response.clone();
  assert.deepEqual(await response.json(), { ok: true });
  assert.equal(await copy.text(), '{"ok":true}');
});

test('http error and null-body statuses (204/304) resolve with their real status', async () => {
  const { window, requests } = setupClassicBridge();
  const p404 = window.mngFetch('https://music.163.com/api/search/get/web');
  window.__splNativeFetchDone(requests[0].id, JSON.stringify({ status: 404, body: 'missing', headers: {} }));
  const r404 = await p404;
  assert.equal(r404.status, 404);
  assert.equal(r404.ok, false);

  const p204 = window.mngFetch('https://api.spotify.com/no-content');
  window.__splNativeFetchDone(requests[1].id, JSON.stringify({ status: 204, body: 'ignored', headers: {} }));
  const r204 = await p204;
  assert.equal(r204.status, 204);
  assert.equal(await r204.text(), '');
});

test('binary payload survives base64 transport across native bridge', async () => {
  const { window, requests } = setupClassicBridge();
  const pending = window.mngFetch('https://api.spotify.com/test');
  window.__splNativeFetchDone(
    requests[0].id,
    JSON.stringify({ status: 200, body: '', bodyBase64: 'AP8B', headers: { 'content-type': 'application/octet-stream' } })
  );
  const response = await pending;
  assert.deepEqual(Array.from(new Uint8Array(await response.arrayBuffer())), [0, 255, 1]);
});

test('AbortSignal cancels the native request and rejects with AbortError', async () => {
  const { window, requests, cancelled } = setupClassicBridge();
  const controller = new AbortController();
  const promise = window.mngFetch('https://api.spotify.com/test', { signal: controller.signal });
  controller.abort();
  await assert.rejects(promise, (err) => err.name === 'AbortError');
  assert.deepEqual(cancelled, [requests[0].id]);
});

test('spicy and netease lyrics use async native bridge methods only', () => {
  const spicy = extractInjection('SpicyLyrics.kt');
  const netease = extractInjection('NeteaseLyrics.kt');
  assert.ok(!spicy.includes('AndBridge.spicyLyrics('));
  assert.ok(spicy.includes('AndBridge.spicyLyricsAsync('));
  assert.ok(!netease.includes('AndBridge.nFetch('));
  assert.ok(netease.includes('window.mngFetch(url, options)'));
});

test('cancelled SpicyLyrics request on track switch does not poison cache with null', async () => {
  const trackA = 'AAAAAAAAAAAAAAAAAAAAAA';
  const trackB = 'BBBBBBBBBBBBBBBBBBBBBB';
  const calls = [];
  const cancelled = [];
  let onTrack = null;

  const AndBridge = {
    spicyLyricsAsync: (reqId, id) => calls.push({ reqId, id }),
    cancelFetch: (reqId) => cancelled.push(reqId),
  };
  const window = {
    __spicyLyricsEnabled: true,
    fetch: async () => new Response('', { status: 404 }),
    splOnTrackChange: (fn) => { onTrack = fn; },
    splCurrentTrackSnapshot: () => ({ name: 'Song A', artist: 'Artist A' }),
  };
  const document = { title: '', querySelector: () => null };
  const ctx = vm.createContext({
    window, document, AndBridge, Headers, Response,
    setTimeout: () => 1, clearTimeout: () => {},
    setInterval: () => 1, clearInterval: () => {},
    Date, Promise, JSON,
  });
  vm.runInContext(extractInjection('SpicyLyrics.kt'), ctx);

  // Start track A, switch to track B before A responds -> A is cancelled and must not cache null.
  onTrack('spotify:track:' + trackA, trackA);
  assert.equal(calls.length, 1);
  onTrack('spotify:track:' + trackB, trackB);
  assert.equal(cancelled.length, 1);
  assert.equal(cancelled[0], calls[0].reqId);

  // Switch back to track A -> should issue a fresh request instead of returning cached null.
  onTrack('spotify:track:' + trackA, trackA);
  assert.equal(calls.length, 3);
  const third = calls[2];
  assert.equal(third.id, trackA);

  const lyricPayload = { lyrics: { syncType: 'LINE_SYNCED', lines: [{ startTimeMs: '0', words: 'Hello' }] } };
  window.__splNativeLyricsDone(third.reqId, JSON.stringify(lyricPayload));
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(window.spicyLyrics.has(trackA), true);
});

test('player and Android notification trackers initialize independently of native play button', () => {
  const main = extractInjection('MainLoop.kt');
  const tracker = extractInjection('AndroidTracker.kt');
  const playerSrc = readInjectionSource('SpotilolPlayer.kt');
  assert.ok(main.includes('setTimeout(function(){'));
  assert.ok(main.includes('addAndAuto();'));
  assert.ok(main.indexOf('addAndAuto();') < main.indexOf('window.wirePlayBtn'));
  assert.ok(tracker.includes('__splStatusWatch = setInterval'));
  assert.ok(playerSrc.includes('pl.__splReady=true'));
  assert.ok(playerSrc.includes("if(npb) npb.style.display=''"));
});
