const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const { extractInjection } = require('./helpers.cjs');

const A = 'AAAAAAAAAAAAAAAAAAAAAA';
const B = 'BBBBBBBBBBBBBBBBBBBBBB';
const C = 'CCCCCCCCCCCCCCCCCCCCCC';

function makeLink(title, id) {
  return {
    isConnected: true,
    textContent: title,
    getAttribute: (attr) => (attr === 'href' ? (id ? '/track/' + id : '#') : null),
    closest: () => null,
  };
}

function makeWidget(id, title, artist, artwork = 'https://img/current.jpg') {
  const link = id !== undefined ? makeLink(title, id) : null;
  const artistNode = artist !== undefined ? { textContent: artist } : null;
  const imageNode = artwork ? { src: artwork } : null;
  const root = {
    link,
    contains: (node) => node === root.link,
    querySelector: (sel) => {
      if (sel === 'a[href*="/track/"]') return root.link;
      if (sel.includes('context-item-info-title')) return root.link;
      if (sel === 'a[data-testid="context-item-info-artist"]') return artistNode;
      if (sel === 'img[data-testid="cover-art-image"]') return imageNode;
      return null;
    },
  };
  return root;
}

function createMediaRuntime({
  widget = null,
  bar = null,
  globalLink = null,
  session = null,
  oldId = null,
  cached = null,
  createTreeWalker = null,
} = {}) {
  let activeWidget = widget;
  const events = [];
  const window = {
    splTrackId: oldId,
    __curTrackId: oldId,
    __curTrackName: oldId ? 'Previous song' : null,
    __curTrackArtist: oldId ? 'Previous artist' : null,
    __curTrackCover: oldId ? 'https://img/previous.jpg' : null,
    __splTrackMeta: cached || (oldId ? { [oldId]: { name: 'Previous song', artist: 'Previous artist' } } : Object.create(null)),
  };
  const document = {
    querySelector: (sel) => {
      if (sel === '[data-testid="now-playing-widget"]') return activeWidget;
      if (sel.includes('now-playing-bar')) return bar;
      if (sel === 'a[data-testid="context-item-link"]') return globalLink;
      return null;
    },
    querySelectorAll: (sel) => {
      if (sel === 'a[data-testid="context-item-link"]') return globalLink ? [globalLink] : [];
      return [];
    },
    ...(createTreeWalker ? { createTreeWalker } : {}),
  };
  const ctx = vm.createContext({
    window,
    document,
    navigator: { mediaSession: session ? { metadata: session } : null },
    location: { pathname: '/playlist/example' },
    track: 'old global title',
    artist: 'old global artist',
    cover: 'old global cover',
    playing: true,
    repmode: 'false',
    isfav: false,
    shuffle: 'off',
    duration: 200000,
    position: 5000,
    lastPos: null,
    lastState: null,
    setTimeout: () => 0,
    Date,
    Promise,
    JSON,
    AndBridge: {
      recMediaStatus: (raw) => events.push(JSON.parse(raw)),
      recMediaPosition: () => {},
    },
  });
  vm.runInContext(extractInjection('MediaUpdater.kt'), ctx);
  return { window, document, events, setWidget: (w) => { activeWidget = w; } };
}

function createNativeBarFixture({ tokens = [], cached = {}, nativeText = null, innerText = null, link = null } = {}) {
  const bar = {
    textContent: nativeText === null ? tokens.join('') : nativeText,
    innerText: innerText === null ? tokens.join('\n') : innerText,
    querySelector: (sel) => {
      if (link && /context-item-link|\/track\//.test(sel)) return link;
      if (link && /context-item-info-artist|\/artist\//.test(sel)) return { textContent: link.artist };
      return null;
    },
  };
  const entries = tokens.map((s) => ({
    nodeValue: s,
    parentElement: { tagName: 'SPAN', parentElement: bar, getAttribute: () => null },
  }));
  const rt = createMediaRuntime({
    bar,
    cached,
    createTreeWalker: (root, what) => {
      assert.equal(root, bar);
      assert.equal(what, 4);
      let i = 0;
      return { nextNode: () => entries[i++] || null };
    },
  });
  return { ...rt, bar };
}

test('media status pairs title, artist, artwork and album from the same current song', () => {
  const rt = createMediaRuntime({ widget: makeWidget(A, 'Song A', 'Artist A', 'https://img/a'), oldId: A });
  rt.window.updMedia();
  assert.equal(rt.events.at(-1).id, A);

  rt.setWidget(makeWidget(B, 'Song B', 'Artist B', 'https://img/b'));
  rt.window.__splTrackMeta[B] = { album: 'Album B' };
  rt.window.updMedia();
  const b = rt.events.at(-1);
  assert.deepEqual(
    { id: b.id, track: b.track, artist: b.artist, cover: b.cover, album: b.album },
    { id: B, track: 'Song B', artist: 'Artist B', cover: 'https://img/b', album: 'Album B' }
  );
});

test('during a transition never leak old global title or cover as the new song', () => {
  const rt = createMediaRuntime({ widget: makeWidget(A, 'Song A', 'Artist A', 'https://img/a'), oldId: A });
  rt.window.updMedia();
  rt.setWidget(makeWidget(C, '', '', ''));
  rt.window.updMedia();
  const c = rt.events.at(-1);
  assert.equal(c.id, C);
  assert.equal(c.track, '');
  assert.equal(c.artist, '');
  assert.equal(c.cover, '');
});

test('background track metadata prefetch does not overwrite active globals', async () => {
  let currentId = A;
  const response = {
    canonical_uri: 'spotify:track:' + B,
    name: 'Song B',
    artist: [{ name: 'Artist B' }],
    album: { name: 'Album B', cover_group: { image: [] } },
  };
  const window = {
    fetch: async () => new Response(JSON.stringify(response)),
    splPlayingTrackId: () => currentId,
    __curTrackId: A,
    __curTrackName: 'Song A',
    __curTrackAlbum: 'Album A',
  };
  const ctx = vm.createContext({ window, Response, JSON, Promise, Date });
  vm.runInContext(extractInjection('FetchOverride.kt'), ctx);

  const res = await window.fetch('https://api.spotify.com/metadata/4/track/' + B);
  await res.text();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(window.__curTrackId, A);
  assert.equal(window.__curTrackName, 'Song A');
  assert.equal(window.__splTrackMeta[B].name, 'Song B');
});

test('TrackObserver always queries the first active link instead of caching a moved anchor', () => {
  const root = makeWidget(A, 'Song A', 'Artist A');
  const next = makeWidget(B, 'Song B', 'Artist B');
  let observer;
  const window = { dispatchEvent: () => {}, __splBusy: false };
  const document = { querySelector: (sel) => (sel === '[data-testid="now-playing-widget"]' ? root : null) };
  class MutationObserver {
    constructor(cb) { this.cb = cb; observer = this; }
    observe() {}
    disconnect() {}
  }
  const ctx = vm.createContext({
    window, document, AndBridge: { dbg: () => {} }, MutationObserver,
    performance, CustomEvent: class CustomEvent {}, setInterval: () => 1, clearInterval: () => {},
  });
  vm.runInContext(extractInjection('TrackObserver.kt'), ctx);
  assert.equal(window.splTrackId, A);
  root.link = next.link;
  root.contains = () => true;
  observer.cb();
  assert.equal(window.splTrackId, B);
});

test('anonymous native bar text nodes expose title and artist and ignore Chinese/English controls', () => {
  const cn = createNativeBarFixture({
    tokens: ['山川', '李榮浩', '0:01', '调整播放进度', '4:52', '调整音量'],
    nativeText: '山川李榮浩0:01调整播放进度4:52调整音量',
  });
  const s1 = cn.window.splCurrentTrackSnapshot();
  assert.equal(s1.name, '山川');
  assert.equal(s1.artist, '李榮浩');
  assert.equal(s1.id, null);

  const enOnlyControls = createNativeBarFixture({
    tokens: ['0:01', 'Change progress', '4:52', 'Change volume', 'Pause'],
    cached: { [A]: { name: 'Previous song', artist: 'Previous artist' } },
  });
  assert.equal(enOnlyControls.window.splCurrentTrackSnapshot(), null);
  enOnlyControls.window.updMedia();
  assert.equal(enOnlyControls.events.length, 0);
});

test('fused native bar text matches cached title+artist only at prefix without substring false hits', () => {
  const fused = createNativeBarFixture({
    tokens: ['山川李榮浩0:01调整播放进度4:52调整音量'],
    cached: { [A]: { name: '山川', artist: '李榮浩', album: 'Album', cover: 'https://img/cur.jpg' } },
    innerText: '山川李榮浩0:01调整播放进度4:52调整音量',
  });
  const s = fused.window.splCurrentTrackSnapshot();
  assert.equal(s.id, A);
  assert.equal(s.name, '山川');
  assert.equal(s.artist, '李榮浩');
  assert.equal(s.album, 'Album');
  assert.equal(s.cover, 'https://img/cur.jpg');

  const substringTrap = createNativeBarFixture({
    tokens: ['山川', '李榮浩', '0:01'],
    cached: { [A]: { name: '川', artist: '李榮浩' } },
  });
  const s2 = substringTrap.window.splCurrentTrackSnapshot();
  assert.equal(s2.id, null);
  assert.equal(s2.name, '山川');
  assert.equal(s2.artist, '李榮浩');
});

test('Media Session acts as fallback when DOM selectors are absent, while verified widget wins', () => {
  const fallback = createMediaRuntime({
    session: {
      title: 'Session Song',
      artist: 'Session Artist',
      album: 'Session Album',
      artwork: [{ src: 'https://img/session.jpg' }],
    },
    oldId: A,
  });
  const s1 = fallback.window.splCurrentTrackSnapshot();
  assert.equal(s1.id, null);
  assert.equal(s1.name, 'Session Song');
  assert.equal(s1.cover, 'https://img/session.jpg');

  const verified = createMediaRuntime({
    widget: makeWidget(B, 'New Actual Song', 'New Artist'),
    session: { title: 'Previous song', artist: 'Previous artist' },
    oldId: A,
  });
  const s2 = verified.window.splCurrentTrackSnapshot();
  assert.equal(s2.id, B);
  assert.equal(s2.name, 'New Actual Song');
  assert.equal(s2.artist, 'New Artist');
});

test('podcasts return null from splCurrentTrackSnapshot and resolve through splActiveMedia', () => {
  const podcastWidget = {
    querySelector: (sel) => {
      if (sel === 'a[data-testid="context-item-info-show"]') return { textContent: 'My Podcast' };
      if (sel.includes('context-item-info-title')) return { textContent: 'Episode 1' };
      if (sel === 'img[data-testid="cover-art-image"]') return { src: 'https://img/ep.jpg' };
      return null;
    },
  };
  const rt = createMediaRuntime({ widget: podcastWidget });
  assert.equal(rt.window.splCurrentTrackSnapshot(), null);
  const media = rt.window.splActiveMedia();
  assert.equal(media.isEpisode, true);
  assert.equal(media.name, 'Episode 1');
  assert.equal(media.artist, 'My Podcast');
  assert.equal(media.cover, 'https://img/ep.jpg');
});
