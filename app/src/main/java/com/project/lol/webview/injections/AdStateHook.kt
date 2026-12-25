package com.project.lol.webview.injections

/**
 * Page-level ad-state hook (ported from Blockify's page-hook.js) plus lightweight
 * ad-mute and stall-recovery fallback.
 *
 * 1. Observes player-state payloads from fetch (/state, connect-state) and WebSocket.
 * 2. Harvests MP3 ad file IDs (avoiding fMP4/OGG/AAC/EME IDs whose replacement with
 *    silent.mp3 would crash MSE decoding) and publishes them to AdIdStore immediately.
 * 3. Tracks whether playback is currently in an ad slot: mutes any non-MP3 ad streams
 *    that pass through untouched, restores audio immediately on track return, and
 *    recovers if an ad stream errors out or stalls (e.g. under unstable networks).
 */
object AdStateHook {
    const val CONTENT = """
        (function(){
            if (window.__splAdStateHook) return;
            window.__splAdStateHook = 1;

            var MAX_IDS = 32;
            var MAX_JSON = 8000000;
            var STALL_MS = 8000;
            var RECOVER_COOLDOWN_MS = 5000;
            var RECOVER_COOLDOWN_MAX_MS = 30000;
            var ENDED_GRACE_MS = 3000;
            var PAUSED_GRACE_MS = 15000;
            var AD_SLOT_MAX_MS = 60000;
            var knownIds = Object.create(null);
            var idOrder = [];
            var lastPub = '';
            var dirty = false;
            var textDecoder = null;
            var ID_RE = /^[a-zA-Z0-9_-]{8,128}$/;

            var adActive = false;
            var adWatchTimer = null;
            var lastMusicUri = null;
            var lastMediaTime = -1;
            var stalledSince = 0;
            var endedSince = 0;
            var pausedSince = 0;
            var adActiveSince = 0;
            var lastRecoverAt = 0;
            var recoverTries = 0;

            function safeId(v) {
                return typeof v === 'string' && ID_RE.test(v);
            }

            function remember(v) {
                if (!safeId(v) || knownIds[v]) return;
                knownIds[v] = 1;
                idOrder.push(v);
                dirty = true;
                while (idOrder.length > MAX_IDS) {
                    delete knownIds[idOrder.shift()];
                }
            }

            function publish() {
                if (!dirty) return;
                var ser;
                try { ser = JSON.stringify(idOrder); } catch (e) { return; }
                dirty = false;
                if (ser === lastPub) return;
                lastPub = ser;
                try { AndBridge.recAdContentIds(ser); } catch (e) {}
                try { AndBridge.dbg('i', 'adIds=' + idOrder.length); } catch (e) {}
            }

            function isAdTrack(t) {
                if (!t) return false;
                var m = t.metadata || {};
                var cands = [
                    t.content_type, t.contentType, t.type,
                    m.content_type, m.contentType,
                    m.is_ad, m.isAd,
                    t.is_ad, t.isAd
                ];
                for (var i = 0; i < cands.length; i++) {
                    var v = cands[i];
                    if (v === true) return true;
                    if (typeof v === 'string') {
                        var u = v.toUpperCase();
                        if (u === 'AD' || u === 'ADVERTISEMENT' || u === 'TRUE') return true;
                    }
                }
                var uri = (m.uri || t.uri || '');
                return typeof uri === 'string' && uri.indexOf('spotify:ad:') === 0;
            }

            function isExplicitMp3Entry(e) {
                if (!e || typeof e !== 'object') return false;
                var fmt = String(e.format || e.codec || '').toUpperCase();
                var mime = String(e.mime_type || e.mimeType || '').toLowerCase();
                return fmt.indexOf('MP3') !== -1 || mime.indexOf('mpeg') !== -1 || mime.indexOf('mp3') !== -1;
            }

            function isExplicitNonMp3Entry(e) {
                if (!e || typeof e !== 'object') return false;
                var fmt = String(e.format || e.codec || '').toUpperCase();
                var mime = String(e.mime_type || e.mimeType || '').toLowerCase();
                if (fmt && fmt.indexOf('MP3') === -1) return true;
                if (mime && mime.indexOf('mpeg') === -1 && mime.indexOf('mp3') === -1) return true;
                return false;
            }

            function recordEntryIds(e) {
                if (typeof e === 'string') { remember(e); return; }
                if (!e || typeof e !== 'object') return;
                remember(e.file_id);
                remember(e.fileId);
                remember(e.id);
            }

            function harvestManifest(man) {
                if (!man || typeof man !== 'object') return;
                // Always harvest file_ids_mp3 and MP3-compatible external entries.
                var mp3Groups = [man.file_ids_mp3, man.file_ids_external];
                for (var g = 0; g < mp3Groups.length; g++) {
                    var group = mp3Groups[g];
                    if (!group || !group.length) continue;
                    for (var i = 0; i < group.length; i++) {
                        if (isExplicitNonMp3Entry(group[i])) continue;
                        recordEntryIds(group[i]);
                    }
                }
                // file_ids / alternatives may hold fMP4/OGG/AAC/Widevine streams:
                // only harvest entries explicitly marked as MP3 to avoid MSE decode stalls.
                var mixedGroups = [man.file_ids, man.alternatives];
                for (var m = 0; m < mixedGroups.length; m++) {
                    var list = mixedGroups[m];
                    if (!list || !list.length) continue;
                    for (var j = 0; j < list.length; j++) {
                        if (isExplicitMp3Entry(list[j])) recordEntryIds(list[j]);
                    }
                }
            }

            function trackUriOf(t) {
                if (!t) return null;
                var uri = (t.metadata && t.metadata.uri) || t.uri || null;
                return (typeof uri === 'string' && uri.indexOf('spotify:track:') === 0) ? uri : null;
            }

            function resolveCurrentTrack(sm, tracks) {
                if (!sm || !tracks || !tracks.length) return null;
                if (Array.isArray(sm.states) && typeof sm.current_state_index === 'number') {
                    var st = sm.states[sm.current_state_index];
                    if (st && typeof st.track === 'number' && tracks[st.track]) return tracks[st.track];
                }
                if (typeof sm.current_track_index === 'number' && tracks[sm.current_track_index]) {
                    return tracks[sm.current_track_index];
                }
                return null;
            }

            function allMediaEls() {
                try { return document.querySelectorAll('audio,video'); } catch (e) { return []; }
            }

            function activeMediaEl() {
                if (typeof window.splMediaEl === 'function') {
                    try { var el = window.splMediaEl(); if (el) return el; } catch (e) {}
                }
                var els = allMediaEls();
                for (var i = 0; i < els.length; i++) {
                    if (els[i].currentSrc || els[i].src || els[i].srcObject) return els[i];
                }
                return els[0] || null;
            }

            function muteAdMedia(mute) {
                var els = allMediaEls();
                for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    try {
                        if (mute) {
                            if (!el.muted) { el.muted = true; el.__splAdMuted = true; }
                        } else if (el.__splAdMuted) {
                            el.muted = false;
                            el.__splAdMuted = false;
                        }
                    } catch (e) {}
                }
            }

            function isAdDomVisible() {
                try {
                    return !!document.querySelector(
                        '[data-testid="ad-slot"], [data-testid="context-item-info-ad-subtitle"], a[data-testid="context-item-link"][href*="spotify.com/ad"]'
                    );
                } catch (e) { return false; }
            }

            function resetRecoveryState() {
                lastMediaTime = -1;
                stalledSince = 0;
                endedSince = 0;
                pausedSince = 0;
                recoverTries = 0;
            }

            function recoverCooldownMs() {
                if (recoverTries < 3) return RECOVER_COOLDOWN_MS;
                var ms = RECOVER_COOLDOWN_MS * Math.pow(2, recoverTries - 3);
                return Math.min(ms, RECOVER_COOLDOWN_MAX_MS);
            }

            function forceResumeMusic() {
                var resumeUri = lastMusicUri || window.splTrackUri || window.__curTrackUri || null;
                if (resumeUri && typeof window.playFromUri === 'function') {
                    try { window.playFromUri(resumeUri); return true; } catch (e) {}
                }
                if (typeof window.actSkipForward === 'function') {
                    try { window.actSkipForward(); return true; } catch (e) {}
                }
                return false;
            }

            function attemptAdRecovery(el, hasError, forceResume) {
                var now = Date.now();
                if (now - lastRecoverAt < recoverCooldownMs()) return;
                lastRecoverAt = now;
                recoverTries++;
                try { AndBridge.dbg('w', 'ad stall recovery #' + recoverTries + (hasError ? ' (error)' : '')); } catch (e) {}

                // Deadlocked slot (media ended/paused/too long): seeking the ad
                // element cannot help, go straight to a fresh-context play.
                if (forceResume) {
                    if (forceResumeMusic()) return;
                }

                // Step 1: if the ad audio element is seekable and not errored, nudge it to end or play.
                if (recoverTries === 1 && el && !hasError) {
                    try {
                        var dur = Number(el.duration);
                        if (isFinite(dur) && dur > 0.2 && dur < 300) {
                            el.currentTime = Math.max(0, dur - 0.05);
                        }
                        var p = el.play();
                        if (p && typeof p.catch === 'function') p.catch(function() {});
                        return;
                    } catch (e) {}
                }

                // Step 2: try a normal resume (or reload errored element) before forcing track replay.
                if (recoverTries < 3) {
                    if (hasError && el && typeof el.load === 'function') {
                        try { el.load(); } catch (e) {}
                    }
                    if (typeof window.actPlayPause === 'function') {
                        try { window.actPlayPause(true); return; } catch (e) {}
                    }
                }

                // Step 3: last resort for a deadlocked ad slot — re-trigger last known music track.
                forceResumeMusic();
            }

            function checkAdPlayback() {
                if (!adActive) return;
                // Auto-clear ad state if normal track link is back and no ad DOM marker remains.
                try {
                    if (!isAdDomVisible() && typeof window.splPlayingTrackId === 'function' && window.splPlayingTrackId()) {
                        setAdActive(false);
                        return;
                    }
                } catch (e) {}

                muteAdMedia(true);
                var now = Date.now();
                var el = activeMediaEl();

                // Hard cap: an ad slot that outlives any real ad is deadlocked
                // server-side (e.g. socket dropped mid-ad). Force a fresh
                // context play, the same action that unsticks it manually.
                if (adActiveSince && now - adActiveSince >= AD_SLOT_MAX_MS) {
                    attemptAdRecovery(el, false, true);
                    return;
                }
                if (!el) return;

                var hasError = !!el.error;
                if (hasError) {
                    attemptAdRecovery(el, true);
                    return;
                }
                if (el.ended) {
                    // Silent replacement ended but the slot did not advance:
                    // give the state machine a short grace, then force resume.
                    // (Previously this returned forever and the slot deadlocked.)
                    if (!endedSince) endedSince = now;
                    else if (now - endedSince >= ENDED_GRACE_MS) {
                        attemptAdRecovery(el, false, true);
                    }
                    return;
                }
                endedSince = 0;

                if (el.paused) {
                    // Paused is not stalled; do not burn recovery tries on it.
                    // Only a long pause inside an ad slot counts as deadlock.
                    stalledSince = 0;
                    if (!pausedSince) pausedSince = now;
                    else if (now - pausedSince >= PAUSED_GRACE_MS) {
                        attemptAdRecovery(el, false, true);
                    }
                    return;
                }
                pausedSince = 0;

                var ct = Number(el.currentTime || 0);
                if (lastMediaTime >= 0 && Math.abs(ct - lastMediaTime) < 0.05) {
                    if (!stalledSince) stalledSince = now;
                    else if (now - stalledSince >= STALL_MS) {
                        stalledSince = now;
                        attemptAdRecovery(el, false);
                    }
                } else {
                    // Real progress: the slot is alive, reset recovery budget.
                    if (lastMediaTime >= 0 && ct > lastMediaTime) recoverTries = 0;
                    lastMediaTime = ct;
                    stalledSince = 0;
                }
            }

            function setAdActive(next) {
                next = !!next;
                if (next === adActive) {
                    if (adActive) muteAdMedia(true);
                    return;
                }
                adActive = next;
                window.__splAdActive = adActive;
                adActiveSince = adActive ? Date.now() : 0;
                resetRecoveryState();
                if (adWatchTimer) { clearInterval(adWatchTimer); adWatchTimer = null; }
                if (adActive) {
                    muteAdMedia(true);
                    adWatchTimer = setInterval(checkAdPlayback, 2000);
                } else {
                    muteAdMedia(false);
                }
            }

            function inspectTracks(tracks) {
                if (!tracks || !tracks.length) return;
                for (var i = 0; i < tracks.length; i++) {
                    var t = tracks[i];
                    if (!isAdTrack(t)) continue;
                    harvestManifest(t.manifest);
                    if (!isExplicitNonMp3Entry(t)) {
                        remember(t.file_id);
                        remember(t.fileId);
                    }
                }
            }

            function inspectStateMachine(sm) {
                if (!sm || typeof sm !== 'object') return;
                var tracks = sm.tracks || sm.track_list || (sm.queue && sm.queue.tracks) || null;
                inspectTracks(sm.tracks);
                inspectTracks(sm.track_list);
                if (sm.queue && typeof sm.queue === 'object') inspectTracks(sm.queue.tracks);

                var cur = resolveCurrentTrack(sm, tracks);
                if (cur) {
                    if (isAdTrack(cur)) {
                        setAdActive(true);
                    } else {
                        var uri = trackUriOf(cur);
                        if (uri) lastMusicUri = uri;
                        setAdActive(false);
                    }
                }
            }

            function inspectPayload(p) {
                if (!p || typeof p !== 'object') return;
                inspectStateMachine(p.state_machine);
                inspectStateMachine(p.stateMachine);
                if (p.payloads && p.payloads.length) {
                    for (var i = 0; i < p.payloads.length; i++) {
                        var e = p.payloads[i];
                        if (e && typeof e === 'object') {
                            inspectStateMachine(e.state_machine);
                            inspectStateMachine(e.stateMachine);
                        }
                    }
                }
                publish();
            }

            function parseJson(v) {
                if (typeof v !== 'string' || v.length > MAX_JSON) return null;
                try { return JSON.parse(v); } catch (e) { return null; }
            }

            function inspectSocketData(v) {
                if (typeof v === 'string') {
                    if (v.indexOf('state_machine') === -1 && v.indexOf('stateMachine') === -1) return;
                    var p = parseJson(v);
                    if (p) inspectPayload(p);
                    return;
                }
                if (typeof Blob === 'function' && v instanceof Blob) {
                    if (v.size <= MAX_JSON) v.text().then(inspectSocketData).catch(function() {});
                    return;
                }
                if (typeof ArrayBuffer === 'function' && v instanceof ArrayBuffer) {
                    if (v.byteLength <= MAX_JSON) {
                        try {
                            if (!textDecoder) textDecoder = new TextDecoder();
                            inspectSocketData(textDecoder.decode(v));
                        } catch (e) {}
                    }
                }
            }

            // Wrap fetch outside FetchOverride so state responses are observed in all modes.
            var pageFetch = window.fetch;
            if (typeof pageFetch === 'function') {
                window.fetch = function(input, init) {
                    var p = pageFetch.apply(this, arguments);
                    try {
                        var url = (typeof input === 'string') ? input : ((input && input.url) || '');
                        if (url.indexOf('/state') !== -1 || url.indexOf('connect-state') !== -1) {
                            Promise.resolve(p).then(function(res) {
                                try {
                                    res.clone().json().then(inspectPayload).catch(function() {});
                                } catch (e) {}
                            }).catch(function() {});
                        }
                    } catch (e) {}
                    return p;
                };
            }

            // Wrap WebSocket for dealer state pushes.
            var NativeWS = window.WebSocket;
            if (typeof NativeWS === 'function' && !NativeWS.__splWrapped) {
                var WrappedWS = function(url, protocols) {
                    var sock = protocols === undefined ? new NativeWS(url) : new NativeWS(url, protocols);
                    sock.addEventListener('message', function(ev) {
                        try { inspectSocketData(ev.data); } catch (e) {}
                    });
                    return sock;
                };
                WrappedWS.prototype = NativeWS.prototype;
                WrappedWS.CONNECTING = NativeWS.CONNECTING;
                WrappedWS.OPEN = NativeWS.OPEN;
                WrappedWS.CLOSING = NativeWS.CLOSING;
                WrappedWS.CLOSED = NativeWS.CLOSED;
                WrappedWS.__splWrapped = true;
                window.WebSocket = WrappedWS;
            }

            if (typeof window.addEventListener === 'function') {
                window.addEventListener('trackchange', function(ev) {
                    var uri = ev && ev.detail;
                    if (typeof uri === 'string' && uri.indexOf('spotify:track:') === 0) {
                        lastMusicUri = uri;
                        if (adActive && !isAdDomVisible()) setAdActive(false);
                    }
                });
            }

            window.__splAdStateHookApi = {
                inspectPayload: inspectPayload,
                checkAdPlayback: checkAdPlayback,
                setAdActive: setAdActive,
                isAdActive: function() { return adActive; }
            };
        })();
    """
}
