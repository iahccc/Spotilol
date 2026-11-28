const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { extractInjection } = require('./helpers.cjs');

const webviewDir = path.resolve(__dirname, '../app/src/main/java/com/project/lol/webview');
const bridgePath = path.resolve(__dirname, '../app/src/main/java/com/project/lol/bridge/SpotifyBridge.kt');

function setupAdStateHook({ mediaEls = [], nowFn = () => Date.now() } = {}) {
  const published = [];
  const actions = [];
  const listeners = {};
  const AndBridge = {
    recAdContentIds: (raw) => published.push(JSON.parse(raw)),
    dbg: () => {},
  };
  const window = {
    fetch: async () => new Response('{}'),
    addEventListener: (type, fn) => {
      (listeners[type] = listeners[type] || []).push(fn);
    },
    actPlayPause: (play) => actions.push(['actPlayPause', play]),
    playFromUri: (uri) => actions.push(['playFromUri', uri]),
    actSkipForward: () => actions.push(['actSkipForward']),
  };
  const document = {
    querySelector: () => null,
    querySelectorAll: (sel) => (sel === 'audio,video' ? mediaEls : []),
  };
  const FakeDate = { now: () => nowFn() };
  const ctx = vm.createContext({
    window,
    document,
    AndBridge,
    Date: FakeDate,
    JSON,
    Promise,
    String,
    Number,
    Math,
    Array,
    Object,
    isFinite,
    setInterval: () => 1,
    clearInterval: () => {},
  });
  vm.runInContext(extractInjection('AdStateHook.kt'), ctx);
  return {
    window,
    api: window.__splAdStateHookApi,
    published,
    actions,
    emit: (type, detail) => (listeners[type] || []).forEach((fn) => fn({ detail })),
  };
}

test('AdStateHook harvests MP3 ad IDs only and ignores fMP4/OGG/AAC ad streams', () => {
  const rt = setupAdStateHook();
  rt.api.inspectPayload({
    state_machine: {
      tracks: [
        {
          content_type: 'AD',
          manifest: {
            file_ids_mp3: ['mp3_ad_file_0001'],
            file_ids_external: [
              { file_id: 'ext_mp3_ad_0002', format: 'MP3_96' },
              { file_id: 'ext_mp4_ad_0003', format: 'MP4_128' },
            ],
            file_ids: [
              { file_id: 'ogg_ad_file_0004', format: 'OGG_VORBIS_160' },
              { file_id: 'mp4_ad_file_0005', mime_type: 'audio/mp4' },
              { file_id: 'explicit_mp3_0006', mime_type: 'audio/mpeg' },
            ],
            alternatives: [{ file_id: 'aac_ad_file_0007', codec: 'AAC' }],
          },
        },
        {
          content_type: 'TRACK',
          manifest: { file_ids_mp3: ['normal_music_0008'] },
        },
      ],
    },
  });

  assert.equal(rt.published.length, 1);
  assert.deepEqual(rt.published[0], ['mp3_ad_file_0001', 'ext_mp3_ad_0002', 'explicit_mp3_0006']);
});

test('AdStateHook mutes ad media and restores original mute state when normal track resumes', () => {
  const adAudio = { muted: false, currentSrc: 'https://cdn/ad', currentTime: 0, duration: 30, play: () => Promise.resolve() };
  const userMutedEl = { muted: true, currentSrc: '', currentTime: 0, duration: 0 };
  const rt = setupAdStateHook({ mediaEls: [adAudio, userMutedEl] });

  rt.api.inspectPayload({
    state_machine: {
      current_state_index: 0,
      states: [{ track: 0 }],
      tracks: [{ content_type: 'TRACK', metadata: { uri: 'spotify:track:AAAAAAAAAAAAAAAAAAAAAA' } }],
    },
  });
  assert.equal(rt.api.isAdActive(), false);
  assert.equal(adAudio.muted, false);

  // Enter ad slot -> mute active media, leave pre-muted element untouched.
  rt.api.inspectPayload({
    state_machine: {
      current_state_index: 0,
      states: [{ track: 0 }],
      tracks: [{ content_type: 'AD', metadata: { uri: 'spotify:ad:12345' } }],
    },
  });
  assert.equal(rt.api.isAdActive(), true);
  assert.equal(adAudio.muted, true);
  assert.equal(userMutedEl.muted, true);

  // Track changes back to normal music -> restore audio immediately.
  rt.emit('trackchange', 'spotify:track:BBBBBBBBBBBBBBBBBBBBBB');
  assert.equal(rt.api.isAdActive(), false);
  assert.equal(adAudio.muted, false);
  assert.equal(userMutedEl.muted, true);
});

test('AdStateHook progressively recovers stalled or errored ad playback without restarting service', () => {
  let clock = 1000;
  let playCalls = 0;
  let loadCalls = 0;
  const media = {
    muted: false,
    ended: false,
    error: null,
    currentSrc: 'https://cdn/ad.mp3',
    currentTime: 0,
    duration: 15,
    play: () => { playCalls++; return Promise.resolve(); },
    load: () => { loadCalls++; },
  };
  const rt = setupAdStateHook({ mediaEls: [media], nowFn: () => clock });

  // Remember previous music track, then enter ad state.
  rt.emit('trackchange', 'spotify:track:AAAAAAAAAAAAAAAAAAAAAA');
  rt.api.setAdActive(true);

  // First check records time=0; second check starts stall timer; 9s later triggers step 1 (seek+play).
  rt.api.checkAdPlayback();
  clock += 2000;
  rt.api.checkAdPlayback();
  clock += 9000;
  rt.api.checkAdPlayback();
  assert.equal(playCalls, 1);
  assert.ok(media.currentTime >= 14.9);

  // Simulate decode/network error after cooldown -> step 2 reloads & resumes.
  media.error = { code: 2 };
  clock += 6000;
  rt.api.checkAdPlayback();
  assert.equal(loadCalls, 1);
  assert.deepEqual(rt.actions[0], ['actPlayPause', true]);

  // Still errored after cooldown -> step 3 re-plays last known music track.
  clock += 6000;
  rt.api.checkAdPlayback();
  assert.deepEqual(rt.actions[1], ['playFromUri', 'spotify:track:AAAAAAAAAAAAAAAAAAAAAA']);

  // Further checks do not loop past MAX_RECOVER_TRIES.
  clock += 10000;
  rt.api.checkAdPlayback();
  assert.equal(rt.actions.length, 2);
});

test('native ad interceptor drops synchronous /audio/ sniffing and serves CORS + Range headers', () => {
  const clientSrc = fs.readFileSync(path.join(webviewDir, 'SpotifyWebViewClient.kt'), 'utf8');
  const blockerSrc = fs.readFileSync(path.join(webviewDir, 'helpers/AdBlocker.kt'), 'utf8');
  const bridgeSrc = fs.readFileSync(bridgePath, 'utf8');

  // No synchronous /audio/ sniff on WebView IO thread.
  assert.ok(!blockerSrc.includes('scdn.co/audio/'));
  assert.ok(!blockerSrc.includes('spotifycdn.com/audio/'));
  assert.ok(!clientSrc.includes('isAdAudioUrl('));

  // Tracking/pixel endpoints return analytics JSON with CORS instead of silent.mp3.
  assert.ok(blockerSrc.includes('"adeventtracker.spotify.com"'));
  assert.ok(blockerSrc.includes('"pixel.spotify.com"'));
  assert.ok(blockerSrc.includes('fun isNonMp3AssetUrl('));
  assert.ok(blockerSrc.includes('fun shouldSilenceAdAudio('));

  // Silent MP3 responses include CORS, OPTIONS preflight, Accept-Ranges, 206 Partial Content and 416.
  assert.ok(clientSrc.includes('Access-Control-Allow-Origin'));
  assert.ok(clientSrc.includes('Accept-Ranges'));
  assert.ok(clientSrc.includes('Content-Range'));
  assert.ok(clientSrc.includes('206, "Partial Content"'));
  assert.ok(clientSrc.includes('416, "Range Not Satisfiable"'));
  assert.ok(!clientSrc.includes('WebResourceResponse("audio/mpeg", null, silent)'));

  // AdIdStore updates synchronously in recAdContentIds without waiting on mainHandler.post.
  const recAdStart = bridgeSrc.indexOf('fun recAdContentIds(');
  const recAdEnd = bridgeSrc.indexOf('fun playLoaded(', recAdStart);
  assert.ok(recAdStart > 0 && recAdEnd > recAdStart);
  assert.ok(!bridgeSrc.slice(recAdStart, recAdEnd).includes('mainHandler.post'));
});
