package com.project.lol.webview.injections

object MediaUpdater {
    const val CONTENT = """
        (function(){
            var TRACK_ID_RE = /\/track\/([a-zA-Z0-9]{22})/;
            var TIME_RE = /^\d{1,3}:\d{2}(?::\d{2})?$/;
            var CONTROL_NOISE_RE = /^(?:调整播放进度|调整音量|播放进度|音量|播放|暂停|下一首|上一首|播放队列|播放列表|change progress|change volume|play|pause|next|previous|queue|lyrics|mute|unmute|shuffle|repeat)$/i;
            var WIDGET_SEL = '[data-testid="now-playing-widget"]';
            var BAR_SEL = 'aside[data-testid="now-playing-bar"], [data-testid="now-playing-bar"]';
            var TITLE_SEL = 'a[data-testid="context-item-link"], a[data-testid="context-item-info-title"], [data-testid="context-item-info-title"]';

            function trim(v) { return String(v == null ? '' : v).trim(); }

            function extractTrackId(el) {
                var href = el && el.getAttribute ? (el.getAttribute('href') || '') : '';
                var m = TRACK_ID_RE.exec(href);
                return m ? m[1] : null;
            }

            function isNoiseLabel(text) {
                return !text || text.length > 100 || TIME_RE.test(text) || CONTROL_NOISE_RE.test(text);
            }

            function isControlAncestor(node, stopAt) {
                for (var e = node; e && e !== stopAt; e = e.parentElement) {
                    var tag = (e.tagName || '').toLowerCase();
                    if (tag === 'button' || tag === 'input' || tag === 'svg' || tag === 'script' ||
                        tag === 'style' || tag === 'select' || tag === 'textarea') return true;
                    if (e.getAttribute) {
                        var role = e.getAttribute('role');
                        if (role === 'slider' || role === 'progressbar') return true;
                        if (/progress|volume|seek/i.test(e.getAttribute('data-testid') || '')) return true;
                    }
                }
                return false;
            }

            function extractBarLabels(bar) {
                var labels = [];
                if (typeof document.createTreeWalker === 'function') {
                    var walker = document.createTreeWalker(bar, 4), node, steps = 0;
                    while ((node = walker.nextNode()) && ++steps <= 180 && labels.length < 6) {
                        if (isControlAncestor(node.parentElement, bar)) continue;
                        var text = trim(node.nodeValue);
                        if (!isNoiseLabel(text)) labels.push(text);
                    }
                }
                if (!labels.length && typeof bar.innerText === 'string') {
                    var lines = bar.innerText.split(/\n+/).map(trim).filter(function(s) { return !isNoiseLabel(s); });
                    if (lines.length > 1) labels = lines.slice(0, 2);
                }
                return labels;
            }

            function matchCachedBarTrack(bar, verifiedId) {
                var visible = (bar.textContent || '').replace(/\s+/g, '');
                if (!visible) return null;
                var cache = window.__splTrackMeta || {};
                var keys = Object.keys(cache);
                var best = null, bestScore = 0;
                for (var i = 0; i < keys.length && i < 500; i++) {
                    var key = keys[i];
                    if (verifiedId && key !== verifiedId) continue;
                    var meta = cache[key];
                    if (!meta) continue;
                    var tn = String(meta.name || '').replace(/\s+/g, '');
                    var an = String(meta.artist || '').replace(/\s+/g, '');
                    if (!tn || !an || visible.indexOf(tn) !== 0) continue;
                    var tail = visible.slice(tn.length, tn.length + an.length + 10);
                    var artistPos = tail.indexOf(an);
                    if (artistPos < 0 || artistPos > 10) continue;
                    var score = tn.length + an.length - artistPos;
                    if (score > bestScore) {
                        bestScore = score;
                        best = { id: key, name: meta.name, artist: meta.artist, album: meta.album || '', cover: meta.cover || '' };
                    }
                }
                return best;
            }

            function readWidgetMeta(requiredId) {
                try {
                    var w = document.querySelector(WIDGET_SEL);
                    if (!w || w.querySelector('a[data-testid="context-item-info-show"]')) return null;
                    var titleEl = requiredId ? w.querySelector('a[href*="/track/"]') : w.querySelector(TITLE_SEL);
                    if (requiredId && extractTrackId(titleEl) !== requiredId) return null;
                    var name = trim(titleEl && titleEl.textContent);
                    if (!requiredId && (!name || name === 'No track')) return null;
                    var artistEl = w.querySelector('a[data-testid="context-item-info-artist"]');
                    var imgEl = w.querySelector('img[data-testid="cover-art-image"]');
                    var out = {};
                    if (name) out.name = name;
                    var artistName = trim(artistEl && artistEl.textContent);
                    if (artistName) out.artist = artistName;
                    if (imgEl && imgEl.src) out.cover = window.splUpCoverUrl(imgEl.src);
                    return out;
                } catch (e) { return null; }
            }

            window.splUpCoverUrl = function(url) {
                if (!url) return null;
                return url.replace(/ab67616d0000[0-9a-f]{4}/i, 'ab67616d0000b273');
            };

            window.splPlayingTrackId = function() {
                try {
                    var w = document.querySelector(WIDGET_SEL);
                    if (w) return extractTrackId(w.querySelector('a[href*="/track/"]'));
                    return window.splTrackId || null;
                } catch (e) { return null; }
            };

            window.splMergeTrackMeta = function(id, patch) {
                if (!id || !patch) return null;
                window.__splTrackMeta = window.__splTrackMeta || {};
                var cur = window.__splTrackMeta[id];
                if (!cur) { cur = { uri: 'spotify:track:' + id }; window.__splTrackMeta[id] = cur; }
                for (var k in patch) { if (patch[k] != null && cur[k] == null) cur[k] = patch[k]; }
                return cur;
            };

            window.splWidgetMeta = function(id) {
                return id ? readWidgetMeta(id) : null;
            };

            window.splEpisodeMeta = function() {
                try {
                    var w = document.querySelector(WIDGET_SEL);
                    var show = w && w.querySelector('a[data-testid="context-item-info-show"]');
                    if (!show) return null;
                    var titleEl = w.querySelector('a[data-testid="context-item-info-title"], a[data-testid="context-item-link"]');
                    var imgEl = w.querySelector('img[data-testid="cover-art-image"]');
                    return {
                        id: null,
                        key: 'episode',
                        name: trim(titleEl && titleEl.textContent),
                        artist: trim(show.textContent),
                        album: '',
                        cover: (imgEl && imgEl.src) || '',
                        isEpisode: true
                    };
                } catch (e) { return null; }
            };

            window.splNativeNowPlayingMeta = function() {
                try {
                    var bar = document.querySelector(BAR_SEL);
                    var titleEl = bar && bar.querySelector(TITLE_SEL + ', a[href*="/track/"]');
                    if (!titleEl && !bar) {
                        var matches = document.querySelectorAll('a[data-testid="context-item-link"]');
                        if (matches.length === 1) titleEl = matches[0];
                    }
                    if (!titleEl && !bar) return null;

                    var container = bar || (titleEl.closest && titleEl.closest(
                        WIDGET_SEL + ', [data-testid="now-playing-bar"], footer, aside'));
                    var name = trim(titleEl && titleEl.textContent);
                    var artistEl = container && container.querySelector(
                        'a[data-testid="context-item-info-artist"], a[href*="/artist/"], a[data-testid="context-item-info-show"]');
                    var artistName = trim(artistEl && artistEl.textContent);
                    var id = extractTrackId(titleEl);
                    var coverEl = container && container.querySelector('img[data-testid="cover-art-image"], img[src]');
                    var artwork = (coverEl && coverEl.src) || '';

                    if (bar && (!name || !artistName)) {
                        var labels = extractBarLabels(bar);
                        if (!name && labels.length) name = labels[0];
                        if (!artistName && labels.length > 1) artistName = labels[labels[0] === name ? 1 : 0] || '';
                    }

                    if (bar) {
                        var matched = matchCachedBarTrack(bar, id);
                        if (matched) {
                            if (!id) id = matched.id;
                            if (!titleEl) {
                                name = matched.name;
                                artistName = matched.artist;
                            } else {
                                if (!name) name = matched.name;
                                if (!artistName) artistName = matched.artist;
                            }
                            if (!artwork) artwork = matched.cover;
                        }
                    }

                    if (!name || name === 'No track') return null;
                    return { id: id, name: name, artist: artistName, album: '', cover: artwork };
                } catch (e) { return null; }
            };

            window.splSessionNowPlayingMeta = function() {
                try {
                    var metadata = navigator.mediaSession && navigator.mediaSession.metadata;
                    if (!metadata || !metadata.title) return null;
                    var arts = metadata.artwork || [], cover = '';
                    for (var i = arts.length - 1; i >= 0; i--) {
                        if (arts[i] && /^https?:\/\//i.test(arts[i].src || '')) { cover = arts[i].src; break; }
                    }
                    return {
                        id: null,
                        name: trim(metadata.title),
                        artist: trim(metadata.artist),
                        album: trim(metadata.album),
                        cover: cover
                    };
                } catch (e) { return null; }
            };

            window.splCurrentTrackSnapshot = function() {
                var hasWidget = !!document.querySelector(WIDGET_SEL);
                var id = hasWidget ? window.splPlayingTrackId() : null;
                var nativeMeta = window.splNativeNowPlayingMeta();
                var sessionMeta = window.splSessionNowPlayingMeta();
                var looseWidget = readWidgetMeta(null);

                if (!id && nativeMeta && nativeMeta.id) id = nativeMeta.id;
                if (id && nativeMeta && nativeMeta.id && nativeMeta.id !== id) nativeMeta = null;

                var widget = id ? readWidgetMeta(id) : null;
                var cached = (id && window.__splTrackMeta && window.__splTrackMeta[id]) || null;
                var current = (id && id === window.__curTrackId) ? {
                    name: window.__curTrackName,
                    artist: window.__curTrackArtist,
                    album: window.__curTrackAlbum,
                    cover: window.__curTrackCover
                } : null;

                var main = (widget && widget.name && widget) ||
                    (cached && cached.name && cached) ||
                    (nativeMeta && nativeMeta.id === id && nativeMeta.name && nativeMeta) ||
                    (looseWidget && looseWidget.name && looseWidget) ||
                    (sessionMeta && sessionMeta.name && sessionMeta) ||
                    (nativeMeta && nativeMeta.name && nativeMeta) ||
                    (current && current.name && current);

                if (!main || !main.name) {
                    if (!id) return null;
                    return { id: id, key: id, name: '', artist: '', album: '', cover: '' };
                }

                var name = trim(main.name);
                var artistName = trim(main.artist);
                var album = trim(main.album);
                var cover = trim(main.cover);
                var candidates = [widget, cached, current, nativeMeta, sessionMeta, looseWidget];

                for (var i = 0; i < candidates.length; i++) {
                    var v = candidates[i];
                    if (!v) continue;
                    var sameTrack = !!(id && (v === cached || v === current || v === widget));
                    if (!sameTrack && (!v.name || trim(v.name) !== name)) continue;
                    if (id && v.id && v.id !== id) continue;
                    if (!artistName && v.artist) artistName = trim(v.artist);
                    if (!album && v.album) album = trim(v.album);
                    if (!cover && v.cover) cover = trim(v.cover);
                }

                return {
                    id: id || null,
                    key: id || ('visible:' + name + '|' + artistName),
                    name: name,
                    artist: artistName,
                    album: album,
                    cover: cover
                };
            };

            window.splActiveMedia = function() {
                return window.splCurrentTrackSnapshot() || window.splEpisodeMeta();
            };

            window.splRowMeta = function(id) {
                try {
                    var onAlbumPage = location.pathname.indexOf('/album/') !== -1;
                    var rows = document.querySelectorAll('div[data-testid="tracklist-row"]');
                    for (var i = 0; i < rows.length; i++) {
                        var row = rows[i];
                        if (row.closest && row.closest('.playlistRecommenderContainer, [data-testid="recommended-track"]')) continue;
                        var link = row.querySelector('a[data-testid="internal-track-link"]') || row.querySelector('a[href*="/track/"]');
                        if (!link || (link.getAttribute('href') || '').indexOf(id) === -1) continue;
                        var out = {};
                        var t = trim(link.textContent);
                        if (t) out.name = t;
                        var arts = [], as = row.querySelectorAll('a[href*="/artist/"]');
                        for (var j = 0; j < as.length; j++) {
                            var nm = trim(as[j].textContent);
                            if (nm && arts.indexOf(nm) === -1) arts.push(nm);
                        }
                        if (arts.length) out.artist = arts.join(', ');
                        var al = row.querySelector('a[href*="/album/"]');
                        if (al) { var an = trim(al.textContent); if (an) out.album = an; }
                        var img = row.querySelector('img');
                        if (img && img.src) out.cover = window.splUpCoverUrl(img.src);
                        if (!out.album && onAlbumPage) {
                            var h1 = document.querySelector('main h1');
                            if (h1) { var hn = trim(h1.textContent); if (hn) out.album = hn; }
                            if (!out.cover) {
                                var og = document.querySelector('meta[property="og:image"]');
                                if (og) { var oc = og.getAttribute('content'); if (oc) out.cover = window.splUpCoverUrl(oc); }
                            }
                        }
                        return out;
                    }
                } catch (e) {}
                return null;
            };

            window.splEnsureTrackMeta = function(id) {
                if (!id) return Promise.resolve();
                window.__splMetaRuns = window.__splMetaRuns || {};
                window.__splTrackMeta = window.__splTrackMeta || {};
                var existing = window.__splTrackMeta[id] || null;
                if (existing && existing.album != null) return Promise.resolve();
                if (window.__splMetaRuns[id]) return window.__splMetaRuns[id];

                var sigOf = function(m) { return m ? [(m.name || ''), (m.artist || ''), (m.album || ''), (m.cover || '')].join('|') : ''; };
                var lastSig = sigOf(existing);

                var promote = function() {
                    if (window.splPlayingTrackId() !== id) return;
                    var m = window.__splTrackMeta && window.__splTrackMeta[id];
                    var s = sigOf(m);
                    if (s === lastSig) return;
                    lastSig = s;
                    window.__curTrackId = id;
                    window.__curTrackUri = 'spotify:track:' + id;
                    if (m && m.name) window.__curTrackName = m.name;
                    if (m && m.artist) window.__curTrackArtist = m.artist;
                    if (m && m.album) window.__curTrackAlbum = m.album;
                    if (m && m.cover) window.__curTrackCover = m.cover;
                    window.lastState = null;
                    if (window.updMedia && typeof track !== 'undefined') { try { window.updMedia(); } catch (e) {} }
                };

                var attempt = function(n, resolve) {
                    try {
                        var wm = window.splWidgetMeta(id);
                        if (wm) window.splMergeTrackMeta(id, wm);
                        var rm = window.splRowMeta(id);
                        if (rm) window.splMergeTrackMeta(id, rm);
                    } catch (e) {}
                    promote();
                    var m = window.__splTrackMeta && window.__splTrackMeta[id];
                    if ((m && m.album != null) || n >= 3) {
                        delete window.__splMetaRuns[id];
                        resolve();
                        return;
                    }
                    setTimeout(function() { attempt(n + 1, resolve); }, [400, 600, 800][n]);
                };

                var p = new Promise(function(resolve) { attempt(0, resolve); });
                window.__splMetaRuns[id] = p;
                return p;
            };

            window.updMedia = function() {
                var media = window.splActiveMedia();
                if (!media) return;
                var name = media.name || (media.isEpisode ? (track || '') : '');
                var artistName = media.artist || (media.isEpisode ? (artist || '') : '');
                var album = media.album || '';
                var artwork = media.cover || (media.isEpisode ? (cover || '') : '');
                var mediaId = media.key || media.id || 'episode';

                var restart = (typeof position === 'number' && typeof lastPos === 'number' && position < lastPos - 2000);
                lastPos = position;
                if (restart) lastState = null;

                var currState = [mediaId, name, artistName, playing, repmode, isfav, shuffle, album, duration, artwork].join('|');
                if (currState !== lastState) {
                    lastState = currState;
                    AndBridge.recMediaStatus(JSON.stringify({
                        id: mediaId,
                        artist: artistName,
                        track: name,
                        album: album,
                        playing: playing,
                        repeat: repmode,
                        fav: isfav,
                        shuffle: shuffle,
                        duration: duration,
                        position: position,
                        cover: artwork
                    }));
                } else {
                    AndBridge.recMediaPosition(position);
                }
            };

            window.__splEnsureTrackMetaSafe = function(id) {
                try {
                    var p = window.splEnsureTrackMeta(id);
                    if (p && typeof p.catch === 'function') {
                        p.catch(function(e) {
                            try { AndBridge.dbg('e', 'meta ensure failed: ' + (e && e.message || e)); } catch (_) {}
                        });
                    }
                    return p;
                } catch (e) { return null; }
            };

            try {
                if (typeof window.splOnTrackChange === 'function') {
                    window.splOnTrackChange(function(uri, id) {
                        if (!id) return;
                        if (window.__curTrackId === id) {
                            window.__splEnsureTrackMetaSafe(id);
                            return;
                        }
                        var m = (window.__splTrackMeta && window.__splTrackMeta[id]) || null;
                        window.__curTrackId = id;
                        window.__curTrackUri = uri;
                        window.__curTrackName = m ? m.name : null;
                        window.__curTrackArtist = m ? m.artist : null;
                        window.__curTrackAlbum = m ? m.album : null;
                        window.__curTrackCover = m ? m.cover : null;
                        window.lastState = null;
                        window.__splEnsureTrackMetaSafe(id);
                        if (typeof track !== 'undefined') { try { window.updMedia(); } catch (e) {} }
                    });
                }
            } catch (e) {}
        })();
    """
}
