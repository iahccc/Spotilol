const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const { extractInjection, readInjectionSource } = require('./helpers.cjs');

const playerSource = readInjectionSource('SpotilolPlayer.kt');

function createVisibilityHarness({
  hideEmpty = true,
  playing = false,
  title = 'No track',
  media = null,
  widgetMedia = false,
  progress = false,
} = {}) {
  const classes = new Set();
  const state = { hideEmpty, playing, title, media, widgetMedia, progress };
  const nativeBar = { style: { display: 'none' } };
  const custom = {
    __splReady: true,
    classList: {
      toggle: (name, on) => (on ? classes.add(name) : classes.delete(name)),
      contains: (name) => classes.has(name),
    },
  };
  const window = {
    __splHideEmpty: state.hideEmpty,
    splActiveMedia: () => state.media,
    splIsPlaying: () => state.playing,
  };
  const document = {
    getElementById: (id) => (id === 'spl-track' ? { textContent: state.title } : null),
    querySelector: (sel) => {
      if (sel === '[data-testid="now-playing-widget"]') {
        return state.widgetMedia ? { querySelector: () => ({}) } : null;
      }
      if (sel === '[data-testid="playback-progressbar"] input[type="range"]') {
        return state.progress ? {} : null;
      }
      return null;
    },
  };
  const start = playerSource.indexOf('window.splApplyEmpty=function(){');
  const end = playerSource.indexOf('window.splApplyHideTopBar=function(){', start);
  assert.ok(start >= 0 && end > start);
  vm.runInNewContext(playerSource.slice(start, end), { window, document, pl: custom, npb: nativeBar, Date });
  return { window, state, nativeBar, hidden: () => custom.classList.contains('spl-empty') };
}

test('player visibility never hides both custom and native bars, and honors playback signals', () => {
  const h = createVisibilityHarness();
  h.window.splApplyEmpty();
  assert.equal(h.hidden(), true);
  assert.equal(h.nativeBar.style.display, '');

  // Play request window unhides player while metadata loads.
  h.window.__splPlayRequestedAt = Date.now();
  h.window.splApplyEmpty();
  assert.equal(h.hidden(), false);
  assert.equal(h.nativeBar.style.display, 'none');

  h.window.__splPlayRequestedAt = Date.now() - 21000;
  h.window.splApplyEmpty();
  assert.equal(h.hidden(), true);

  // Active playback latches player visible across transient metadata gaps.
  h.state.playing = true;
  h.window.splApplyEmpty();
  assert.equal(h.hidden(), false);
  h.state.playing = false;
  h.window.splApplyEmpty();
  assert.equal(h.hidden(), false);
});

test('custom player omits temporary diagnostic UI and recovers from render exceptions', () => {
  assert.ok(!playerSource.includes('spl-copy-diagnostic'));
  assert.ok(!playerSource.includes('__splPerf'));
  assert.ok(playerSource.includes('window.splActiveMedia'));

  const start = playerSource.indexOf('var rafLastTime=0');
  const end = playerSource.indexOf('var splWasOpen=false;', start);
  assert.ok(start > 0 && end > start);

  const frames = [];
  let recovered = 0;
  const window = {
    __splBusy: false,
    __splBg: false,
    splUpdate: () => { throw new Error('Transient DOM error'); },
  };
  const ctx = vm.createContext({
    window,
    pl: { isConnected: true },
    Date,
    requestAnimationFrame: (fn) => frames.push(fn),
    AndBridge: { dbg: () => {} },
  });
  vm.runInContext(playerSource.slice(start, end) + '\nrafUpdate(500);', ctx);
  assert.equal(frames.length, 1);

  window.splUpdate = () => { recovered++; };
  frames.shift()(800);
  assert.equal(recovered, 1);
  assert.equal(frames.length, 1);
});

test('actPlayPause(true) resumes playback even when document is hidden (notification/BT)', () => {
  let clicks = 0;
  let playingState = false;
  const scheduled = [];
  const playBtn = {
    disabled: false,
    getAttribute: () => null,
    click: () => { clicks++; },
  };
  const window = {
    pBtn: playBtn,
    splIsPlaying: () => playingState,
  };
  const document = {
    hidden: true,
    documentElement: { contains: () => true },
    querySelector: () => null,
    querySelectorAll: () => [],
  };
  const ctx = vm.createContext({
    window,
    document,
    AndBridge: { dbg: () => {}, wakeUp: () => {} },
    setTimeout: (fn) => { scheduled.push(fn); return scheduled.length; },
    clearTimeout: () => {},
  });
  vm.runInContext(extractInjection('PlaybackControls.kt'), ctx);

  // Confirmed paused in background -> must click and retry until playing.
  window.actPlayPause(true);
  assert.equal(clicks, 1);
  assert.equal(scheduled.length, 1);

  // Unknown state during retry must not blindly toggle.
  playingState = null;
  scheduled.shift()();
  assert.equal(clicks, 1);

  // Once confirmed playing, stop clicking.
  playingState = true;
  scheduled.shift()();
  assert.equal(clicks, 1);
});

test('NeteaseLyrics parses LRC, ranks queries, and hits cache without redundant fetches', async () => {
  let fetchCalls = 0;
  const window = {
    track: '山川',
    artist: '李榮浩',
    duration: 240000,
    position: 10000,
    playing: true,
    addEventListener: () => {},
    mngFetch: async (url) => {
      fetchCalls++;
      if (url.includes('/search/')) {
        return new Response(JSON.stringify({
          result: {
            songs: [
              { id: 101, name: '山川 (Live)', artists: [{ name: '李榮浩' }] },
              { id: 102, name: '山川', artists: [{ name: '李榮浩' }] },
            ],
          },
        }), { status: 200 });
      }
      if (url.includes('id=102')) {
        return new Response(JSON.stringify({ lrc: { lyric: '[00:05.50]第一句\n[00:12.00]第二句' } }), { status: 200 });
      }
      return new Response(JSON.stringify({ nolyric: true }), { status: 200 });
    },
  };
  const document = {
    hidden: true,
    visibilityState: 'hidden',
    head: { appendChild: () => {} },
    documentElement: { appendChild: () => {} },
    body: null,
    getElementById: () => null,
    createElement: () => ({ style: {}, setAttribute: () => {}, appendChild: () => {} }),
    addEventListener: () => {},
  };
  const ctx = vm.createContext({
    window,
    document,
    Response,
    AbortController,
    Date,
    Promise,
    JSON,
    Number,
    Math,
    String,
    Array,
    Object,
    encodeURIComponent,
    isFinite,
    setTimeout,
    clearTimeout,
    setInterval: () => 1,
    clearInterval: () => {},
    requestAnimationFrame: () => 1,
  });
  vm.runInContext(extractInjection('NeteaseLyrics.kt'), ctx);

  const state = window.__spotilolNeteaseLyrics;
  const h = state._helpers;

  // LRC parser: handles multi-timestamp lines, sorting and deduplication.
  const lines = JSON.parse(JSON.stringify(h.parseLrc('[00:10.00][00:02.50]Line A\n[00:02.50]Line A\n[00:05.125]Line B')));
  assert.deepEqual(lines, [
    { time: 2500, text: 'Line A' },
    { time: 5125, text: 'Line B' },
    { time: 10000, text: 'Line A' },
  ]);

  // Search queries put "title artist" first and stay bounded.
  const queries = h.buildSearchQueries('Song Title (Remastered 2024)', 'Artist Name');
  assert.equal(queries[0], 'Song Title Artist Name');
  assert.ok(queries.length <= 3);

  // Exact match ranks above Live variant.
  const ranked = h.rankSongs(
    [
      { id: 101, name: '山川 (Live)', artists: [{ name: '李榮浩' }] },
      { id: 102, name: '山川', artists: [{ name: '李榮浩' }] },
    ],
    '山川',
    '李榮浩'
  );
  assert.equal(ranked[0].id, 102);

  // First load fetches search + lyric, second load hits cache with zero extra fetches.
  state.trackKey = 'k1';
  h.loadTrack('k1', '山川', '李榮浩');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(state.lines.length, 2);
  assert.equal(state.candidates.length, 2);
  const callsAfterFirst = fetchCalls;
  assert.ok(callsAfterFirst >= 2);

  h.loadTrack('k1', '山川', '李榮浩');
  assert.equal(fetchCalls, callsAfterFirst);
  assert.equal(state.lines.length, 2);
});
