package com.project.lol.webview.injections

/*
 * Synchronized lyrics for the Spotilol player via Netease public Web API.
 * Matching algorithm inspired by Hyun's MIT-licensed userscript
 * "YouTube Music / Spotify Netease lyrics".
 */
object NeteaseLyrics {
    const val CONTENT = """
        (function(){
            if (window.__spotilolNeteaseLyrics) return;

            var SEARCH_URL = 'https://music.163.com/api/search/get/web';
            var LYRIC_URL = 'https://music.163.com/api/song/lyric';
            var EMPTY_CACHE_MS = 120000;
            var ERROR_RETRY_MS = 30000;
            var CACHE_MAX = 60;
            var AUTO_PROBE_LIMIT = 5;

            var state = {
                player: null,
                button: null,
                panel: null,
                scroller: null,
                list: null,
                sourcePicker: null,
                sourceLabel: null,
                sourceMenu: null,
                lineElements: [],
                open: false,
                panelVisible: false,
                manualBrowse: false,
                manualTimer: null,
                trackKey: '',
                lines: [],
                viewKind: 'idle',
                activeIndex: -2,
                generation: 0,
                cache: Object.create(null),
                cacheOrder: [],
                retryAt: 0,
                mountQueued: false,
                keepScreenOn: null,
                nativeController: null,
                candidates: [],
                selectedSource: 0,
                sourceKey: ''
            };

            function addStyles() {
                if (document.getElementById('spotilol-netease-lyrics-style')) return;
                var style = document.createElement('style');
                style.id = 'spotilol-netease-lyrics-style';
                style.textContent =
                    '#spotilolPlayerControls #spl-lyrics{display:flex!important;pointer-events:auto!important;opacity:1!important}' +
                    '#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini){top:8px;bottom:max(8px,env(safe-area-inset-bottom));max-height:none;overflow:hidden}' +
                    '#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini)>.spl-top,#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini)>.spl-row2,#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini)>.spl-bottom,#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini)>.spl-transport{flex-shrink:0}' +
                    '#spotilolPlayerControls .spl-netease-lyrics{box-sizing:border-box;position:relative;display:flex;flex-direction:column;flex:0 0 0;width:100%;min-height:0;max-height:0;opacity:0;overflow:hidden;margin:0;border-radius:12px;background:rgba(255,255,255,.035);transition:opacity .2s,margin .28s;pointer-events:none}' +
                    '#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini) .spl-netease-lyrics{flex:1 1 auto;min-height:72px;max-height:none;opacity:1;margin:0 0 7px;pointer-events:auto}' +
                    '#spotilolPlayerControls.spl-full.spl-lyrics-open{display:flex!important;flex-direction:column!important}' +
                    '#spotilolPlayerControls.spl-full.spl-lyrics-open .spl-top{display:none!important}' +
                    '#spotilolPlayerControls.spl-full.spl-lyrics-open .spl-netease-lyrics{order:1;flex:1 1 0!important;min-height:0!important;max-height:none!important;margin:0 0 8px!important}' +
                    '#spotilolPlayerControls .spl-netease-scroll-wrap{position:relative;flex:1 1 auto;min-height:0;overflow:hidden}' +
                    '#spotilolPlayerControls .spl-netease-scroll-wrap:before,#spotilolPlayerControls .spl-netease-scroll-wrap:after{content:"";position:absolute;z-index:2;left:0;right:0;height:22px;pointer-events:none}' +
                    '#spotilolPlayerControls .spl-netease-scroll-wrap:before{top:0;background:linear-gradient(to bottom,rgba(25,25,25,.92),rgba(25,25,25,0))}' +
                    '#spotilolPlayerControls .spl-netease-scroll-wrap:after{bottom:0;background:linear-gradient(to top,rgba(25,25,25,.92),rgba(25,25,25,0))}' +
                    '#spotilolPlayerControls .spl-netease-scroll{box-sizing:border-box;width:100%;height:100%;min-height:0;overflow-x:hidden;overflow-y:auto;overscroll-behavior-y:contain;touch-action:pan-y;-webkit-overflow-scrolling:touch;scrollbar-width:thin;scrollbar-color:rgba(255,255,255,.2) transparent}' +
                    '#spotilolPlayerControls .spl-netease-scroll::-webkit-scrollbar{width:3px}' +
                    '#spotilolPlayerControls .spl-netease-scroll::-webkit-scrollbar-thumb{background:rgba(255,255,255,.2);border-radius:3px}' +
                    '#spotilolPlayerControls .spl-lyrics-source{display:flex;align-items:center;gap:6px;min-height:34px;padding:4px 8px;flex:0 0 auto;color:rgba(255,255,255,.72);font-size:12px;position:relative;z-index:20;pointer-events:auto;touch-action:manipulation}' +
                    '#spotilolPlayerControls .spl-lyrics-picker{flex:1;min-width:0;display:flex;align-items:center;justify-content:space-between;gap:6px;border:1px solid rgba(255,255,255,.12);border-radius:10px;background:rgba(255,255,255,.06);color:rgba(255,255,255,.9);padding:6px 10px;font-size:12px;cursor:pointer}' +
                    '#spotilolPlayerControls .spl-lyrics-picker-label{flex:1;min-width:0;text-align:left;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}' +
                    '#spotilolPlayerControls .spl-lyrics-picker-arrow{flex:0 0 auto;color:rgba(255,255,255,.55);font-size:13px;line-height:1}' +
                    '#spotilolPlayerControls .spl-lyrics-menu{position:absolute;inset:40px 6px 6px;z-index:100;overflow-y:auto;overscroll-behavior:contain;touch-action:pan-y;-webkit-overflow-scrolling:touch;background:rgba(25,25,29,.98);border:1px solid rgba(255,255,255,.13);border-radius:12px;padding:5px;box-shadow:0 8px 22px rgba(0,0,0,.35)}' +
                    '#spotilolPlayerControls .spl-lyrics-menu[hidden]{display:none!important}' +
                    '#spotilolPlayerControls .spl-lyrics-menu-item{display:block;width:100%;text-align:left;border:0;border-radius:8px;padding:11px 10px;background:transparent;color:#eee;font-size:13px;white-space:normal;cursor:pointer}' +
                    '#spotilolPlayerControls .spl-lyrics-menu-item.spl-selected{background:rgba(255,255,255,.14);font-weight:600}' +
                    '#spotilolPlayerControls .spl-lyrics-menu-empty{padding:16px;color:#bbb;font-size:12px;text-align:center}' +
                    '#spotilolPlayerControls .spl-netease-list{box-sizing:border-box;min-height:100%;padding-left:12px;padding-right:12px}' +
                    '#spotilolPlayerControls .spl-netease-line{box-sizing:border-box;display:flex;align-items:center;justify-content:center;width:100%;min-height:44px;padding:9px 6px;line-height:1.35;overflow-wrap:anywhere;white-space:normal;text-align:center;color:rgba(255,255,255,.38);font-size:14px;transition:color .2s,opacity .2s,transform .2s}' +
                    '#spotilolPlayerControls .spl-netease-current{color:#fff;font-size:17px;font-weight:700;transform:scale(1.02)}' +
                    '#spotilolPlayerControls .spl-netease-list.spl-netease-has-status{display:flex;align-items:center;justify-content:center;padding-top:0!important;padding-bottom:0!important}' +
                    '#spotilolPlayerControls .spl-netease-status{min-height:44px;padding:10px 16px;text-align:center;color:rgba(255,255,255,.68);font-size:14px;font-weight:500}' +
                    '#spotilolPlayerControls.spl-mini .spl-netease-lyrics{flex-basis:0!important;min-height:0!important;max-height:0!important;opacity:0!important;margin:0!important;pointer-events:none!important}' +
                    '@media(max-width:420px){#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini){top:8px;bottom:max(8px,env(safe-area-inset-bottom))}#spotilolPlayerControls .spl-netease-list{padding-left:8px;padding-right:8px}#spotilolPlayerControls .spl-netease-line{min-height:40px;padding:8px 4px;font-size:13px}#spotilolPlayerControls .spl-netease-current{font-size:16px}}' +
                    '@media(orientation:landscape) and (max-height:520px){#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini){top:4px;bottom:max(4px,env(safe-area-inset-bottom));padding-top:6px;padding-bottom:6px}#spotilolPlayerControls.spl-lyrics-open:not(.spl-mini) .spl-netease-lyrics{min-height:56px;margin-bottom:3px}#spotilolPlayerControls .spl-netease-line{min-height:34px;padding:5px 4px;font-size:12px}#spotilolPlayerControls .spl-netease-current{font-size:14px}}';
                (document.head || document.documentElement).appendChild(style);
            }

            function stopPropagation(event) { event.stopPropagation(); }

            function isolateGestures(el) {
                if (!el || el.__splGesturesBound) return;
                el.__splGesturesBound = true;
                ['touchstart', 'touchmove', 'touchend', 'touchcancel', 'mousedown', 'mouseup', 'click', 'pointerdown', 'pointerup'].forEach(function(type) {
                    el.addEventListener(type, stopPropagation, { passive: true });
                });
            }

            function closeSourceMenu() {
                if (!state.sourceMenu || state.sourceMenu.hidden) return;
                state.sourceMenu.hidden = true;
                if (state.sourcePicker) state.sourcePicker.setAttribute('aria-expanded', 'false');
            }

            function abortInFlight() {
                if (state.nativeController) {
                    try { state.nativeController.abort(); } catch (e) {}
                    state.nativeController = null;
                }
            }

            function resetController() {
                abortInFlight();
                state.nativeController = typeof AbortController === 'function' ? new AbortController() : null;
            }

            function clearManualBrowse() {
                if (state.manualTimer) { clearTimeout(state.manualTimer); state.manualTimer = null; }
                state.manualBrowse = false;
            }

            function isPlayerActive() {
                var player = state.player;
                if (!player || !player.isConnected || player.style.display === 'none') return false;
                return getComputedStyle(player).display !== 'none';
            }

            function isLyricsVisible() {
                return !!(state.open && state.player && state.player.isConnected && !state.player.classList.contains('spl-mini') && isPlayerActive());
            }

            function setLyricsKeepScreenOn(enabled, force) {
                enabled = !!enabled;
                if (!force && state.keepScreenOn === enabled) return;
                state.keepScreenOn = enabled;
                try {
                    if (window.AndBridge && typeof AndBridge.setLyricsKeepScreenOn === 'function') {
                        AndBridge.setLyricsKeepScreenOn(enabled);
                    }
                } catch (e) {}
            }

            function syncLyricsKeepScreenOn() {
                setLyricsKeepScreenOn(isLyricsVisible() && document.visibilityState === 'visible' && window.playing === true, false);
            }

            function syncEdgePadding() {
                if (!state.scroller || !state.list || !state.lineElements.length) return;
                var height = state.scroller.clientHeight || 0;
                if (height <= 0) return;
                var first = state.lineElements[0];
                var last = state.lineElements[state.lineElements.length - 1];
                state.list.style.paddingTop = Math.max(12, Math.floor((height - (first.offsetHeight || 44)) / 2)) + 'px';
                state.list.style.paddingBottom = Math.max(12, Math.floor((height - (last.offsetHeight || 44)) / 2)) + 'px';
            }

            function followCurrent(behavior) {
                if (!isLyricsVisible() || state.manualBrowse || !state.scroller || !state.lineElements.length) return;
                syncEdgePadding();
                var index = state.activeIndex < 0 ? 0 : Math.min(state.activeIndex, state.lineElements.length - 1);
                var target = state.lineElements[index];
                if (!target) return;
                var top = target.offsetTop - (state.scroller.clientHeight - target.offsetHeight) / 2;
                top = Math.max(0, Math.min(top, state.scroller.scrollHeight - state.scroller.clientHeight));
                if (typeof state.scroller.scrollTo === 'function') {
                    try { state.scroller.scrollTo({ top: top, behavior: behavior || 'smooth' }); return; } catch (e) {}
                }
                state.scroller.scrollTop = top;
            }

            function resumeFollowingSoon() {
                if (!state.manualBrowse) return;
                if (state.manualTimer) clearTimeout(state.manualTimer);
                state.manualTimer = setTimeout(function() {
                    state.manualTimer = null;
                    state.manualBrowse = false;
                    followCurrent('smooth');
                }, 3000);
            }

            function beginManualBrowse() {
                if (!isLyricsVisible() || !state.lineElements.length) return;
                state.manualBrowse = true;
                if (state.manualTimer) { clearTimeout(state.manualTimer); state.manualTimer = null; }
            }

            function bindScroller(scroller) {
                if (!scroller || scroller.__splLyricsBound) return;
                scroller.__splLyricsBound = true;
                scroller.addEventListener('touchstart', function(e) { stopPropagation(e); beginManualBrowse(); }, { passive: true });
                scroller.addEventListener('touchmove', stopPropagation, { passive: true });
                scroller.addEventListener('touchend', function(e) { stopPropagation(e); resumeFollowingSoon(); }, { passive: true });
                scroller.addEventListener('touchcancel', function(e) { stopPropagation(e); resumeFollowingSoon(); }, { passive: true });
                scroller.addEventListener('wheel', function(e) { stopPropagation(e); beginManualBrowse(); resumeFollowingSoon(); }, { passive: true });
                scroller.addEventListener('mousedown', function(e) { stopPropagation(e); beginManualBrowse(); resumeFollowingSoon(); });
                scroller.addEventListener('click', function(e) { stopPropagation(e); closeSourceMenu(); });
                scroller.addEventListener('scroll', function() { if (state.manualBrowse) resumeFollowingSoon(); }, { passive: true });
                scroller.addEventListener('keydown', function(e) {
                    if (/^(ArrowUp|ArrowDown|PageUp|PageDown|Home|End| )$/.test(e.key || '')) {
                        beginManualBrowse();
                        resumeFollowingSoon();
                    }
                });
            }

            function setOpen(open, forceFollow) {
                var changed = state.open !== !!open;
                var wasVisible = state.panelVisible;
                state.open = !!open;
                if (changed) clearManualBrowse();
                if (!state.open) closeSourceMenu();
                if (state.player) state.player.classList.toggle('spl-lyrics-open', state.open);
                if (state.panel) state.panel.setAttribute('aria-hidden', state.open ? 'false' : 'true');
                if (state.button) {
                    state.button.classList.toggle('spl-active', state.open);
                    state.button.setAttribute('aria-expanded', state.open ? 'true' : 'false');
                }
                state.panelVisible = isLyricsVisible();
                syncLyricsKeepScreenOn();
                if (state.panelVisible) {
                    if (changed || !wasVisible) update();
                    if (changed || forceFollow || !wasVisible) {
                        requestAnimationFrame(function() {
                            syncEdgePadding();
                            if (state.lines.length) renderReady(playbackPositionMs(), true);
                        });
                    }
                }
            }

            function mountPlayer() {
                addStyles();
                var player = document.getElementById('spotilolPlayerControls');
                if (!player) return false;
                var playerChanged = player !== state.player;
                if (!playerChanged && state.panel && state.panel.isConnected && state.list && state.list.isConnected) {
                    return true;
                }

                var panel = player.querySelector('.spl-netease-lyrics');
                if (!panel) {
                    panel = document.createElement('div');
                    panel.className = 'spl-netease-lyrics';
                    panel.setAttribute('aria-label', 'Synchronized lyrics');
                    panel.setAttribute('aria-live', 'off');
                    panel.setAttribute('aria-hidden', 'true');
                    var row2 = player.querySelector('.spl-row2');
                    if (row2) row2.before(panel);
                    else player.appendChild(panel);
                }

                var sourceRow = panel.querySelector('.spl-lyrics-source');
                if (!sourceRow) {
                    sourceRow = document.createElement('div');
                    sourceRow.className = 'spl-lyrics-source';
                    var caption = document.createElement('span');
                    caption.textContent = '歌词来源';
                    var picker = document.createElement('button');
                    picker.type = 'button';
                    picker.className = 'spl-lyrics-picker';
                    picker.setAttribute('aria-label', '选择歌词版本');
                    var label = document.createElement('span');
                    label.className = 'spl-lyrics-picker-label';
                    var arrow = document.createElement('span');
                    arrow.className = 'spl-lyrics-picker-arrow';
                    arrow.setAttribute('aria-hidden', 'true');
                    arrow.textContent = '⌄';
                    picker.appendChild(label);
                    picker.appendChild(arrow);
                    sourceRow.appendChild(caption);
                    sourceRow.appendChild(picker);
                    panel.insertBefore(sourceRow, panel.firstChild);
                }

                var pickerEl = sourceRow.querySelector('.spl-lyrics-picker');
                var labelEl = sourceRow.querySelector('.spl-lyrics-picker-label');
                var menu = panel.querySelector('.spl-lyrics-menu');
                if (!menu) {
                    menu = document.createElement('div');
                    menu.className = 'spl-lyrics-menu';
                    menu.hidden = true;
                    panel.appendChild(menu);
                }

                isolateGestures(sourceRow);
                isolateGestures(menu);
                if (pickerEl && !pickerEl.__splPickerBound) {
                    pickerEl.__splPickerBound = true;
                    pickerEl.onclick = function(e) {
                        e.stopPropagation();
                        menu.hidden = !menu.hidden;
                        renderSourceOptions();
                    };
                }

                var wrap = panel.querySelector('.spl-netease-scroll-wrap');
                var scroller = wrap && wrap.querySelector('.spl-netease-scroll');
                var list = scroller && scroller.querySelector('.spl-netease-list');
                if (!wrap || !scroller || !list) {
                    if (wrap) wrap.remove();
                    wrap = document.createElement('div');
                    wrap.className = 'spl-netease-scroll-wrap';
                    scroller = document.createElement('div');
                    scroller.className = 'spl-netease-scroll';
                    scroller.setAttribute('tabindex', '0');
                    list = document.createElement('div');
                    list.className = 'spl-netease-list';
                    scroller.appendChild(list);
                    wrap.appendChild(scroller);
                    panel.appendChild(wrap);
                }
                bindScroller(scroller);

                var button = player.querySelector('#spl-lyrics');
                if (button) {
                    button.onclick = function(e) {
                        if (e) { e.preventDefault(); e.stopPropagation(); }
                        setOpen(!state.open);
                    };
                    button.removeAttribute('disabled');
                    button.setAttribute('aria-disabled', 'false');
                    button.setAttribute('aria-label', 'Netease lyrics');
                }

                state.player = player;
                state.panel = panel;
                state.scroller = scroller;
                state.list = list;
                state.button = button;
                state.sourcePicker = pickerEl;
                state.sourceLabel = labelEl;
                state.sourceMenu = menu;

                if (playerChanged) {
                    state.lineElements = [];
                    state.activeIndex = -2;
                    clearManualBrowse();
                }
                renderSourceOptions();
                setOpen(state.open, playerChanged);
                renderCurrentState();
                return true;
            }

            function queueMount() {
                if (state.mountQueued) return;
                if (state.player && state.player.isConnected && state.panel && state.panel.isConnected) return;
                state.mountQueued = true;
                setTimeout(function() {
                    state.mountQueued = false;
                    mountPlayer();
                }, 0);
            }

            function normalizeText(value) {
                var text = String(value || '');
                try { text = text.normalize('NFKC'); } catch (e) {}
                text = text.toLowerCase();
                text = text.replace(/\s+(?:feat(?:uring)?\.?|ft\.?)\s+.*$/i, ' ');
                text = text.replace(/\s*[-–—:]\s*(?:\d{4}\s*)?(?:remaster(?:ed)?|live|version|edit|mix|acoustic|instrumental|现场|重制|伴奏).*$/i, ' ');
                text = text.replace(/[\(\[（【][^\)\]）】]*(?:feat(?:uring)?\.?|ft\.?|remaster(?:ed)?|live|version|edit|mix|acoustic|instrumental|现场|重制|伴奏)[^\)\]）】]*[\)\]）】]/gi, ' ');
                try { return text.replace(/[\s\p{P}\p{S}]+/gu, ''); }
                catch (e) { return text.replace(/[\s\W_]+/g, ''); }
            }

            function splitTitle(value) {
                var title = String(value || '');
                try { title = title.normalize('NFKC'); } catch (e) {}
                var masterPattern = /(?:[「『](.+?)[」』])|(?:【.*?】|〖.*?〗|\(.*?\)|（.*?）|\[.*?\])|(\s+-\s+|\s*[\/|:|│]\s*)/i;
                var noiseWords = /\b(MV|PV)\b|\b(?:covered by|feat(?:uring)?\.?|ft\.?)\b.+/gi;

                function parse(text) {
                    if (!text || !text.trim()) return [];
                    var match = text.match(masterPattern);
                    if (!match) return [text];
                    var before = text.substring(0, match.index);
                    var after = text.substring(match.index + match[0].length);
                    var content = match[1];
                    var delimiter = match[2];
                    if (delimiter && (before.trim().length < 2 || after.trim().length < 2)) {
                        var remaining = parse(after);
                        return [before + match[0] + (remaining[0] || '')].concat(remaining.slice(1));
                    }
                    return parse(before).concat(content ? [content] : [], parse(after));
                }

                var parts = [];
                parse(title).forEach(function(part) {
                    part = part.replace(noiseWords, '').replace(/\s+/g, ' ').trim();
                    if (part && parts.indexOf(part) === -1) parts.push(part);
                });
                return parts;
            }

            function buildSearchQueries(title, artist) {
                var parts = splitTitle(title);
                var cleanArtist = String(artist || '').trim();
                try { cleanArtist = cleanArtist.normalize('NFKC'); } catch (e) {}
                if (!parts.length) {
                    var fallback = String(title || '').trim();
                    if (fallback) parts.push(fallback);
                }
                var queries = [];
                function add(q) {
                    q = String(q || '').replace(/\s+/g, ' ').trim();
                    if (q && queries.indexOf(q) === -1 && queries.length < 3) queries.push(q);
                }
                // Try the most specific title + artist query first.
                if (parts[0] && cleanArtist && parts[0] !== cleanArtist) add(parts[0] + ' ' + cleanArtist);
                parts.forEach(add);
                return queries;
            }

            function playbackDurationMs() {
                var value = Number(window.duration);
                if (!isFinite(value) || value <= 0) return 0;
                return value < 10000 ? value * 1000 : value;
            }

            function playbackPositionMs() {
                var value = Number(window.position);
                if (!isFinite(value) || value < 0) return 0;
                var rawDuration = Number(window.duration);
                return isFinite(rawDuration) && rawDuration > 0 && rawDuration < 10000 ? value * 1000 : value;
            }

            function matchText(value) {
                var text = String(value || '');
                try { text = text.normalize('NFKC'); } catch (e) {}
                return text.toLowerCase().trim();
            }

            function normalizedLevenshtein(a, b) {
                a = matchText(a);
                b = matchText(b);
                if (!a || !b) return 0;
                var prev = new Array(b.length + 1);
                var curr = new Array(b.length + 1);
                for (var j = 0; j <= b.length; j++) prev[j] = j;
                for (var i = 1; i <= a.length; i++) {
                    curr[0] = i;
                    for (var k = 1; k <= b.length; k++) {
                        var cost = a.charAt(i - 1) === b.charAt(k - 1) ? 0 : 1;
                        curr[k] = Math.min(curr[k - 1] + 1, prev[k] + 1, prev[k - 1] + cost);
                    }
                    var tmp = prev; prev = curr; curr = tmp;
                }
                return 1 - prev[b.length] / Math.max(a.length, b.length);
            }

            function bonusCompare(fullTitle, searchTitle) {
                var full = matchText(fullTitle);
                var search = matchText(searchTitle);
                if (!full || !search) return 0;
                var weight = 0.5;
                if (full.indexOf(search) === 0) weight *= 2;
                else if (full.indexOf(search) !== -1) weight *= 1.5;
                return weight * normalizedLevenshtein(full, search);
            }

            function scoreSong(song, title, artist, parts) {
                var songTitle = String(song && song.name || '');
                var cleanedTitle = splitTitle(songTitle).join('') || songTitle;
                var averageScore = 0;
                parts.forEach(function(part, index) {
                    var weight = 1 / (index * 2 + 1);
                    averageScore += bonusCompare(cleanedTitle, part) * weight / parts.length;
                });
                var titleScore = Math.max(bonusCompare(songTitle, title) + 0.01, averageScore);
                var songArtists = song && (song.artists || song.ar) || [];
                var artistScore = 0;
                songArtists.forEach(function(item) {
                    artistScore = Math.max(artistScore, bonusCompare(item && item.name ? item.name : item, artist));
                });
                return { song: song, title: titleScore, artist: artistScore, total: titleScore * 10 + artistScore };
            }

            function rankSongs(songs, title, artist) {
                var parts = splitTitle(title);
                if (!parts.length) parts = [String(title || '').trim()];
                return (songs || [])
                    .map(function(song) { return scoreSong(song, title, artist, parts); })
                    .sort(function(a, b) { return b.total - a.total; })
                    .map(function(item) { return item.song; });
            }

            function parseLrc(text) {
                var parsed = [];
                String(text || '').split(/\r?\n/).forEach(function(rawLine) {
                    var timePattern = /\[(\d{1,3}):(\d{2})(?:[\.:](\d{1,3}))?\]/g;
                    var times = [], match;
                    while ((match = timePattern.exec(rawLine)) !== null) {
                        var frac = match[3] || '0';
                        var ms = frac.length === 1 ? Number(frac) * 100
                            : frac.length === 2 ? Number(frac) * 10
                            : Number(frac.substring(0, 3));
                        times.push(Number(match[1]) * 60000 + Number(match[2]) * 1000 + ms);
                    }
                    if (!times.length) return;
                    var content = rawLine.replace(/\[(\d{1,3}):(\d{2})(?:[\.:](\d{1,3}))?\]/g, '').trim();
                    if (!content) return;
                    times.forEach(function(time) { parsed.push({ time: time, text: content }); });
                });
                parsed.sort(function(a, b) { return a.time - b.time; });
                var seen = Object.create(null);
                return parsed.filter(function(line) {
                    var key = line.time + '|' + line.text;
                    if (seen[key]) return false;
                    seen[key] = true;
                    return true;
                });
            }

            function nativeJson(url) {
                if (!window.mngFetch) return Promise.reject(new Error('Native bridge unavailable'));
                var options = { method: 'GET', headers: { Accept: 'application/json' } };
                if (state.nativeController) options.signal = state.nativeController.signal;
                return window.mngFetch(url, options).then(function(response) {
                    if (!response.ok) throw new Error('HTTP ' + response.status);
                    return response.json();
                });
            }

            function searchSongs(query) {
                var url = SEARCH_URL + '?csrf_token=&s=' + encodeURIComponent(query) + '&type=1&offset=0&total=true&limit=10';
                return nativeJson(url).then(function(data) {
                    return data && data.result && Array.isArray(data.result.songs) ? data.result.songs : [];
                });
            }

            function fetchLyrics(id) {
                var url = LYRIC_URL + '?id=' + encodeURIComponent(id) + '&lv=1&kv=1&tv=-1';
                return nativeJson(url).then(function(data) {
                    if (data && (data.nolyric === true || data.sfy === true)) return [];
                    return parseLrc(data && data.lrc && data.lrc.lyric);
                });
            }

            function findSongs(title, artist) {
                var queries = buildSearchQueries(title, artist);
                var songs = [], seen = Object.create(null);
                var successfulSearches = 0;

                function step(index) {
                    if (index >= queries.length) {
                        if (!successfulSearches) return Promise.reject(new Error('All lyric searches failed'));
                        return Promise.resolve(rankSongs(songs, title, artist));
                    }
                    return searchSongs(queries[index]).then(function(results) {
                        successfulSearches++;
                        results.forEach(function(song) {
                            var id = song && (song.id || song.resourceId);
                            if (!id || seen[id]) return;
                            seen[id] = true;
                            songs.push(song);
                        });
                        // Stop early once the primary title+artist query yields results.
                        if (index === 0 && songs.length >= 3) {
                            return rankSongs(songs, title, artist);
                        }
                        return step(index + 1);
                    }).catch(function() {
                        return step(index + 1);
                    });
                }

                return step(0);
            }

            function fetchFirstLyrics(candidates) {
                var limit = Math.min((candidates || []).length, AUTO_PROBE_LIMIT);
                var okCount = 0, errCount = 0;

                function next(index) {
                    if (index >= limit) {
                        if (!okCount && errCount) return Promise.reject(new Error('All lyric requests failed'));
                        return Promise.resolve({ lines: [], index: 0 });
                    }
                    var song = candidates[index];
                    return fetchLyrics(song && (song.id || song.resourceId)).then(
                        function(lines) {
                            okCount++;
                            return lines.length ? { lines: lines, index: index } : next(index + 1);
                        },
                        function() {
                            errCount++;
                            return next(index + 1);
                        }
                    );
                }

                return next(0);
            }

            function renderSourceOptions() {
                var picker = state.sourcePicker, label = state.sourceLabel, menu = state.sourceMenu;
                if (!picker || !label || !menu) return;
                var candidates = state.candidates;
                var chosen = candidates[state.selectedSource];
                label.textContent = chosen ? (chosen.name || '未知歌曲') : '选择歌词版本';
                picker.setAttribute('aria-expanded', menu.hidden ? 'false' : 'true');

                var signature = state.sourceKey + '|' + candidates.map(function(s) { return s.id || s.resourceId; }).join(',');
                if (menu.dataset.signature !== signature) {
                    menu.textContent = '';
                    if (!candidates.length) {
                        var empty = document.createElement('div');
                        empty.className = 'spl-lyrics-menu-empty';
                        empty.textContent = state.trackKey ? '暂无匹配结果，请稍候或换一首歌' : '播放歌曲后可选择歌词版本';
                        menu.appendChild(empty);
                    }
                    candidates.forEach(function(song, index) {
                        var item = document.createElement('button');
                        item.type = 'button';
                        item.className = 'spl-lyrics-menu-item';
                        var artists = (song.artists || song.ar || []).map(function(a) { return a.name || a; }).join('/');
                        item.textContent = (song.name || '未知歌曲') + (artists ? ' — ' + artists : '');
                        item.onclick = function(e) {
                            e.stopPropagation();
                            closeSourceMenu();
                            selectSource(index);
                        };
                        menu.appendChild(item);
                    });
                    menu.dataset.signature = signature;
                }
                Array.prototype.forEach.call(menu.querySelectorAll('.spl-lyrics-menu-item'), function(item, index) {
                    item.classList.toggle('spl-selected', index === state.selectedSource);
                });
            }

            function saveCache(key, entry) {
                if (!Object.prototype.hasOwnProperty.call(state.cache, key)) {
                    state.cacheOrder.push(key);
                    while (state.cacheOrder.length > CACHE_MAX) {
                        delete state.cache[state.cacheOrder.shift()];
                    }
                }
                state.cache[key] = entry;
            }

            function getCachedEntry(key) {
                var entry = state.cache[key];
                if (entry && entry.expiresAt && entry.expiresAt <= Date.now()) {
                    delete state.cache[key];
                    return null;
                }
                return entry || null;
            }

            function selectSource(index) {
                if (!Number.isInteger(index) || index < 0 || index >= state.candidates.length) return;
                resetController();
                state.selectedSource = index;
                renderSourceOptions();
                var key = state.trackKey;
                var request = ++state.generation;
                var candidates = state.candidates.slice();
                showStatus('loading');
                fetchLyrics(candidates[index].id || candidates[index].resourceId).then(function(lines) {
                    if (request !== state.generation || key !== state.trackKey) return;
                    var entry = lines.length
                        ? { kind: 'ready', lines: lines, candidates: candidates, selectedSource: index }
                        : { kind: 'empty', lines: [], candidates: candidates, selectedSource: index, expiresAt: Date.now() + EMPTY_CACHE_MS };
                    saveCache(key, entry);
                    applyCached(entry);
                }).catch(function() {
                    if (request !== state.generation || key !== state.trackKey) return;
                    applyCached({ kind: 'error', lines: [], candidates: candidates, selectedSource: index, expiresAt: Date.now() + ERROR_RETRY_MS });
                });
            }

            function clearList() {
                if (!state.list) return;
                while (state.list.firstChild) state.list.removeChild(state.list.firstChild);
                state.list.classList.remove('spl-netease-has-status');
                state.list.style.paddingTop = '';
                state.list.style.paddingBottom = '';
                state.lineElements = [];
            }

            function renderLyricsList() {
                if (!state.list) return;
                clearList();
                state.viewKind = 'ready';
                var fragment = document.createDocumentFragment();
                state.lines.forEach(function(item, index) {
                    var el = document.createElement('div');
                    el.className = 'spl-netease-line';
                    el.textContent = item.text || '';
                    el.setAttribute('data-index', String(index));
                    fragment.appendChild(el);
                    state.lineElements.push(el);
                });
                state.list.appendChild(fragment);
                requestAnimationFrame(syncEdgePadding);
            }

            function showStatus(kind) {
                clearManualBrowse();
                state.lines = [];
                state.activeIndex = -2;
                state.viewKind = kind || 'idle';
                var text = kind === 'loading' ? 'Searching lyrics...'
                    : kind === 'empty' ? 'No synced lyrics found'
                    : kind === 'error' ? 'Lyrics unavailable'
                    : 'Play a track to load lyrics';
                clearList();
                if (!state.list) return;
                state.list.classList.add('spl-netease-has-status');
                var status = document.createElement('div');
                status.className = 'spl-netease-status';
                status.textContent = text;
                state.list.appendChild(status);
            }

            function renderReady(positionMs, forceFollow) {
                if (!state.lines.length) { showStatus('empty'); return; }
                if (state.lineElements.length !== state.lines.length || !state.lineElements[0] || !state.lineElements[0].isConnected) {
                    renderLyricsList();
                }
                var low = 0, high = state.lines.length - 1, index = -1;
                while (low <= high) {
                    var mid = (low + high) >> 1;
                    if (state.lines[mid].time <= positionMs) { index = mid; low = mid + 1; }
                    else high = mid - 1;
                }
                var changed = index !== state.activeIndex;
                if (!changed && !forceFollow) return;
                if (changed && state.activeIndex >= 0 && state.lineElements[state.activeIndex]) {
                    state.lineElements[state.activeIndex].classList.remove('spl-netease-current');
                    state.lineElements[state.activeIndex].removeAttribute('aria-current');
                }
                state.activeIndex = index;
                if (index >= 0 && state.lineElements[index]) {
                    state.lineElements[index].classList.add('spl-netease-current');
                    state.lineElements[index].setAttribute('aria-current', 'true');
                }
                if ((changed || forceFollow) && !state.manualBrowse) {
                    requestAnimationFrame(function() { followCurrent(forceFollow ? 'auto' : 'smooth'); });
                }
            }

            function renderCurrentState() {
                if (!state.panel || !state.list) return;
                if (state.lines.length) {
                    if (state.lineElements.length !== state.lines.length || !state.lineElements[0] || !state.lineElements[0].isConnected) {
                        renderLyricsList();
                    }
                    renderReady(playbackPositionMs(), false);
                    return;
                }
                var cached = state.trackKey && getCachedEntry(state.trackKey);
                showStatus(cached ? cached.kind : (state.viewKind || 'idle'));
            }

            function applyCached(entry) {
                clearManualBrowse();
                state.lines = entry && entry.kind === 'ready' ? entry.lines : [];
                state.retryAt = entry && entry.kind === 'error' && entry.expiresAt ? entry.expiresAt : 0;
                state.activeIndex = -2;
                if (entry && Array.isArray(entry.candidates)) {
                    state.candidates = entry.candidates;
                    state.selectedSource = Number.isInteger(entry.selectedSource) ? entry.selectedSource : 0;
                    renderSourceOptions();
                }
                if (state.lines.length) {
                    renderLyricsList();
                    renderReady(playbackPositionMs(), true);
                } else {
                    showStatus(entry ? entry.kind : 'idle');
                }
            }

            function loadTrack(key, title, artist) {
                closeSourceMenu();
                state.sourceKey = key;
                var cached = getCachedEntry(key);
                if (cached) {
                    abortInFlight();
                    state.generation++;
                    applyCached(cached);
                    return;
                }

                resetController();
                state.candidates = [];
                state.selectedSource = 0;
                renderSourceOptions();
                var request = ++state.generation;
                state.retryAt = 0;
                state.lines = [];
                state.activeIndex = -2;
                showStatus('loading');

                var matchedCandidates = [];
                findSongs(title, artist).then(function(candidates) {
                    if (request !== state.generation || key !== state.trackKey) return null;
                    matchedCandidates = candidates;
                    state.candidates = candidates;
                    renderSourceOptions();
                    return fetchFirstLyrics(candidates);
                }).then(function(result) {
                    if (result === null || request !== state.generation || key !== state.trackKey) return;
                    var entry = result.lines.length
                        ? { kind: 'ready', lines: result.lines, candidates: matchedCandidates, selectedSource: result.index }
                        : { kind: 'empty', lines: [], candidates: matchedCandidates, selectedSource: 0, expiresAt: Date.now() + EMPTY_CACHE_MS };
                    saveCache(key, entry);
                    applyCached(entry);
                }).catch(function() {
                    if (request !== state.generation || key !== state.trackKey) return;
                    var entry = { kind: 'error', lines: [], candidates: matchedCandidates, selectedSource: 0, expiresAt: Date.now() + ERROR_RETRY_MS };
                    saveCache(key, entry);
                    applyCached(entry);
                });
            }

            function currentTrackInfo() {
                var snap = typeof window.splCurrentTrackSnapshot === 'function' ? window.splCurrentTrackSnapshot() : null;
                var title = String((snap && snap.name) || window.track || '').trim();
                var artist = String((snap && snap.artist) || window.artist || '').trim();
                return { title: title, artist: artist, duration: playbackDurationMs() };
            }

            function update() {
                if (!state.player || !state.player.isConnected) mountPlayer();
                if (document.hidden) { syncLyricsKeepScreenOn(); return; }

                var visible = isLyricsVisible();
                if (visible !== state.panelVisible) {
                    state.panelVisible = visible;
                    clearManualBrowse();
                    if (!visible) closeSourceMenu();
                    else if (state.lines.length) {
                        requestAnimationFrame(function() {
                            syncEdgePadding();
                            renderReady(playbackPositionMs(), true);
                        });
                    }
                }
                syncLyricsKeepScreenOn();
                if (!visible) return;

                var info = currentTrackInfo();
                if (!info.title || !isFinite(info.duration) || info.duration <= 0) {
                    if (state.trackKey || state.lines.length || state.viewKind !== 'idle') {
                        abortInFlight();
                        state.generation++;
                        state.trackKey = '';
                        state.candidates = [];
                        state.selectedSource = 0;
                        renderSourceOptions();
                        showStatus('idle');
                    }
                    return;
                }

                var key = normalizeText(info.title) + '|' + normalizeText(info.artist) + '|' + Math.round(info.duration);
                if (key !== state.trackKey) {
                    state.trackKey = key;
                    loadTrack(key, info.title, info.artist);
                    return;
                }
                if (state.retryAt && Date.now() >= state.retryAt) {
                    delete state.cache[key];
                    state.retryAt = 0;
                    loadTrack(key, info.title, info.artist);
                    return;
                }
                if (state.lines.length) renderReady(playbackPositionMs());
            }

            state._helpers = {
                parseLrc: parseLrc,
                buildSearchQueries: buildSearchQueries,
                rankSongs: rankSongs,
                loadTrack: loadTrack,
                getCachedEntry: getCachedEntry
            };
            window.__spotilolNeteaseLyrics = state;

            if (typeof MutationObserver === 'function' && document.body) {
                var observer = new MutationObserver(queueMount);
                observer.observe(document.body, { childList: true });
                state.observer = observer;
            }
            state.timer = setInterval(update, 250);
            window.addEventListener('resize', function() {
                if (!isLyricsVisible()) return;
                requestAnimationFrame(function() {
                    syncEdgePadding();
                    if (!state.manualBrowse) followCurrent('auto');
                });
            });
            window.addEventListener('pagehide', function() {
                abortInFlight();
                setLyricsKeepScreenOn(false, true);
            });
            document.addEventListener('visibilitychange', function() {
                if (document.visibilityState !== 'visible') setLyricsKeepScreenOn(false, true);
                else syncLyricsKeepScreenOn();
            });
            mountPlayer();
            update();
        })();
    """
}
