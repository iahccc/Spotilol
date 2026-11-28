package com.project.lol.webview.injections

object AndroidTracker {
    const val CONTENT = """
            window.addAndAuto = function(){
                if(aaint) {
                    if(typeof aaint.disconnect==='function') { try { aaint.disconnect(); } catch(e){} }
                    else { clearInterval(aaint); }
                }
                function readTrackState(){
                    var media = typeof window.splActiveMedia === 'function'
                        ? window.splActiveMedia()
                        : (typeof window.splCurrentTrackSnapshot === 'function' ? window.splCurrentTrackSnapshot() : null);
                    if(!media) return;
                    window.__splTrackedId = media.isEpisode ? 'episode' : (media.id || media.key || null);
                    track = media.name || null;
                    artist = media.artist || '';
                    cover = media.cover || null;
                    var rr = document.querySelector('button[data-testid=control-button-repeat]');
                    repmode = rr ? rr.getAttribute('aria-checked') : 'false';
                    shuffle = (typeof window.splShuffleState === 'function') ? window.splShuffleState() : 'off';
                    var fb = document.querySelector('div[data-testid=now-playing-widget]>div:last-child>button');
                    isfav = !!(fb && fb.getAttribute('aria-checked') === 'true');
                    playing = window.splIsPlayingSticky();
                    var rg = document.querySelector('div[data-testid=playback-progressbar] input[type=range]');
                    if(rg) { duration = parseInt(rg.getAttribute('max')); position = parseInt(rg.getAttribute('value')); }
                    else { duration = null; position = null; }
                    updMedia();
                }
                try {
                    var npTarget = document.querySelector('aside[data-testid="now-playing-bar"], [data-testid="now-playing-bar"]') || document.body;
                    var readTimeout;
                    var obs = new MutationObserver(function(){
                        clearTimeout(readTimeout);
                        readTimeout = setTimeout(readTrackState, 200);
                    });
                    obs.observe(npTarget, { childList: true, subtree: true, attributes: true, characterData: true });
                    aaint = obs;
                } catch(e) {
                    aaint = null;
                }
                // Low-frequency fallback in case Spotify stops mutating the observed container.
                if(window.__splStatusWatch) clearInterval(window.__splStatusWatch);
                window.__splStatusWatch = setInterval(function(){
                    try { readTrackState(); } catch(e){}
                }, 1500);
                if(window.__splStatusOff) { try { window.__splStatusOff(); } catch(e){} }
                if(typeof window.splOnTrackChange === 'function'){
                    window.__splStatusOff = window.splOnTrackChange(function(){
                        setTimeout(function(){ try { readTrackState(); } catch(e){} }, 0);
                    });
                }
                readTrackState();
            };
    """
}
