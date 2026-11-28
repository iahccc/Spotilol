package com.project.lol.webview.injections

object SpicyLyrics {
    const val CONTENT = """
        (function(){
            if (window.__spicyLyrics) return;
            window.__spicyLyrics = true;

            var cache = Object.create(null);
            var inFlight = Object.create(null);
            var pending = Object.create(null);
            var seq = 0, generation = 0, activeId = null, nudgeTimer = null;

            function enabled() { return window.__spicyLyricsEnabled !== false; }

            function idFromUri(uri) {
                var m = /spotify:track:([A-Za-z0-9]{22})/.exec(uri || '');
                return m ? m[1] : null;
            }

            function trackMeta() {
                try {
                    var title = '', artist = '', dur = 0;
                    if (typeof window.splCurrentTrackSnapshot === 'function') {
                        var snap = window.splCurrentTrackSnapshot();
                        if (snap) {
                            title = String(snap.name || '').trim();
                            artist = String(snap.artist || '').trim();
                        }
                    }
                    if (!title) {
                        var t = document.querySelector('[data-testid="context-item-info-title"]');
                        if (t) title = (t.textContent || '').trim();
                    }
                    if (!artist) {
                        var a = document.querySelector('[data-testid="context-item-info-artist"]');
                        if (a) artist = (a.textContent || '').trim();
                    }
                    var d = document.querySelector('[data-testid="playback-duration"]');
                    if (d) {
                        var parts = (d.textContent || '').trim().split(':');
                        if (parts.length === 2) dur = (parseInt(parts[0], 10) || 0) * 60 + (parseInt(parts[1], 10) || 0);
                    }
                    if (!title) {
                        var dt = (document.title || '').split(' \u2022 ');
                        if (dt.length >= 2) {
                            title = dt[0].trim();
                            if (!artist) artist = dt[1].trim();
                        }
                    }
                    return { title: title, artist: artist, duration: dur };
                } catch (e) { return { title: '', artist: '', duration: 0 }; }
            }

            window.__splNativeLyricsDone = function(requestId, raw) {
                var task = pending[requestId];
                if (!task) return;
                delete pending[requestId];
                clearTimeout(task.timer);
                var result = null;
                try { if (raw && raw !== 'null') result = JSON.parse(raw); } catch (e) {}
                task.resolve({ cancelled: false, payload: result });
            };

            function cancelPending(requestId) {
                var task = pending[requestId];
                if (!task) return;
                delete pending[requestId];
                clearTimeout(task.timer);
                if (task.id && inFlight[task.id]) delete inFlight[task.id];
                try { AndBridge.cancelFetch(requestId); } catch (e) {}
                task.resolve({ cancelled: true, payload: null });
            }

            function queryNative(id, meta) {
                return new Promise(function(resolve) {
                    var requestId = 'lyr' + Date.now().toString(36) + (++seq).toString(36);
                    var timer = setTimeout(function() { cancelPending(requestId); }, 22000);
                    pending[requestId] = { resolve: resolve, timer: timer, id: id };
                    try {
                        AndBridge.spicyLyricsAsync(requestId, id, meta.title, meta.artist, meta.duration);
                    } catch (e) {
                        clearTimeout(timer);
                        delete pending[requestId];
                        resolve({ cancelled: true, payload: null });
                    }
                });
            }

            function resolve(id) {
                if (!enabled() || !id || id.length !== 22) return Promise.resolve(null);
                if (Object.prototype.hasOwnProperty.call(cache, id)) return Promise.resolve(cache[id]);
                if (inFlight[id]) return inFlight[id];

                var meta = trackMeta();
                var version = generation;
                var task = queryNative(id, meta).then(function(outcome) {
                    if (inFlight[id] === task) delete inFlight[id];
                    if (outcome.cancelled || version !== generation) return null;
                    var payload = outcome.payload;
                    var unsynced = payload && payload.lyrics && payload.lyrics.syncType === 'UNSYNCED';
                    if (!(unsynced && !meta.title)) cache[id] = payload;
                    return payload;
                }).catch(function() {
                    if (inFlight[id] === task) delete inFlight[id];
                    return null;
                });
                inFlight[id] = task;
                return task;
            }

            function patchMetadata(json) {
                if (!json || json.has_lyrics !== undefined) return false;
                var id = idFromUri(json.canonical_uri);
                if (!id) return false;
                if (cache[id]) {
                    json.has_lyrics = true;
                    return true;
                }
                // Warm lyrics cache asynchronously without delaying track metadata.
                resolve(id);
                return false;
            }

            function jsonResponse(obj) {
                var h = new Headers();
                h.set('content-type', 'application/json');
                return new Response(JSON.stringify(obj), { status: 200, statusText: 'OK', headers: h });
            }

            var prev = window.fetch.bind(window);
            window.fetch = function(input, init) {
                if (!enabled()) return prev(input, init);
                var url = typeof input === 'string' ? input : (input && input.url) || '';
                var isMeta = url.indexOf('metadata/4/track/') !== -1;
                var lyr = /color-lyrics\/v2\/track\/([A-Za-z0-9]{22})/.exec(url);
                if (!isMeta && !lyr) return prev(input, init);
                return prev(input, init).then(function(resp) {
                    if (isMeta) {
                        if (resp.status !== 200) return resp;
                        return resp.clone().json().then(function(json) {
                            return patchMetadata(json) ? jsonResponse(json) : resp;
                        }).catch(function() { return resp; });
                    }
                    if (resp.status !== 404) return resp;
                    return resolve(lyr[1]).then(function(payload) {
                        return payload ? jsonResponse(payload) : resp;
                    }).catch(function() { return resp; });
                });
            };

            function nudgeAvailability() {
                try {
                    var btn = document.querySelector('button[data-testid="lyrics-button"]');
                    if (!btn) return false;
                    var keys = Object.keys(btn), fk = null;
                    for (var i = 0; i < keys.length; i++) {
                        if (keys[i].indexOf('__reactFiber$') === 0) { fk = keys[i]; break; }
                    }
                    if (!fk) return false;
                    var node = btn[fk], guard = 0, obs = null;
                    while (node && guard++ < 16) {
                        var hook = node.memoizedState, hg = 0, states = [];
                        while (hook && hg++ < 14) { states.push(hook.memoizedState); hook = hook.next; }
                        for (var j = 0; j < states.length; j++) {
                            var v = states[j];
                            if (v && v.options && v.options.queryKey &&
                                JSON.stringify(v.options.queryKey).indexOf('useLyricsAvailability') !== -1) obs = v;
                        }
                        if (obs) break;
                        node = node.return;
                    }
                    if (!obs || typeof obs.refetch !== 'function') return false;
                    obs.refetch();
                    return true;
                } catch (e) { return false; }
            }

            function armTrackWatch() {
                if (typeof window.splOnTrackChange !== 'function') return;
                window.splOnTrackChange(function(uri, id) {
                    if (!enabled() || !id) return;
                    activeId = id;
                    if (nudgeTimer) { clearInterval(nudgeTimer); nudgeTimer = null; }
                    Object.keys(pending).forEach(function(key) {
                        if (pending[key] && pending[key].id !== id) cancelPending(key);
                    });
                    resolve(id).then(function(payload) {
                        if (!payload || activeId !== id) return;
                        var tries = 0;
                        nudgeTimer = setInterval(function() {
                            tries++;
                            if (activeId !== id) { clearInterval(nudgeTimer); nudgeTimer = null; return; }
                            var b = document.querySelector('button[data-testid="lyrics-button"]');
                            if (b && !b.disabled) { clearInterval(nudgeTimer); nudgeTimer = null; return; }
                            nudgeAvailability();
                            if (tries >= 8) { clearInterval(nudgeTimer); nudgeTimer = null; }
                        }, 2500);
                    });
                });
            }

            window.spicyLyrics = {
                refresh: function() {
                    generation++;
                    cache = Object.create(null);
                    inFlight = Object.create(null);
                    Object.keys(pending).forEach(cancelPending);
                },
                has: function(id) { return !!cache[id]; },
                nudge: nudgeAvailability
            };

            armTrackWatch();
        })();
    """
}
