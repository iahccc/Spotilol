package com.project.lol.webview.injections

object ClassicBridge {
    const val CONTENT = """
        (function(){
            if (window.__splClassicBridgeInstalled) return;
            window.__splClassicBridgeInstalled = true;

            var pending = Object.create(null);
            var pendingCount = 0;
            var seq = 0;

            function asTypeError(message) {
                var e = new Error(message || 'Native network error');
                e.name = 'TypeError';
                return e;
            }

            function asAbortError() {
                try { return new DOMException('The operation was aborted.', 'AbortError'); }
                catch (e) { var ex = new Error('The operation was aborted.'); ex.name = 'AbortError'; return ex; }
            }

            function takePending(id) {
                var entry = pending[id];
                if (!entry) return null;
                delete pending[id];
                pendingCount--;
                clearTimeout(entry.timer);
                if (entry.signal && entry.onAbort) {
                    entry.signal.removeEventListener('abort', entry.onAbort);
                }
                return entry;
            }

            function buildResponse(data, url) {
                var headers = new Headers(data.headers || {});
                var body = data.body || '';
                if (typeof data.bodyBase64 === 'string') {
                    var decoded = atob(data.bodyBase64);
                    var bytes = new Uint8Array(decoded.length);
                    for (var i = 0; i < decoded.length; i++) bytes[i] = decoded.charCodeAt(i);
                    body = bytes;
                }
                if (data.status === 204 || data.status === 205 || data.status === 304) body = null;
                var response = new Response(body, { status: data.status, headers: headers });
                try { Object.defineProperty(response, 'url', { value: url, configurable: true }); } catch (e) {}
                return response;
            }

            window.__splNativeFetchDone = function(id, raw) {
                var entry = takePending(id);
                if (!entry) return;
                try {
                    var data = JSON.parse(raw);
                    if (!data || !data.status) throw asTypeError(data && data.body);
                    entry.resolve(buildResponse(data, entry.url));
                } catch (e) {
                    entry.reject(e);
                }
            };

            window.mngFetch = async function(input, opts) {
                var o = opts || {};
                var req = (typeof Request !== 'undefined' && input instanceof Request) ? input : null;
                var url = req ? req.url : String(input);
                var method = o.method || (req && req.method) || 'GET';
                var h = new Headers(req ? req.headers : undefined);
                if (o.headers) new Headers(o.headers).forEach(function(v, k) { h.set(k, v); });
                var headers = {};
                h.forEach(function(v, k) { headers[k] = v; });

                var body = null;
                if (Object.prototype.hasOwnProperty.call(o, 'body') && o.body !== undefined && o.body !== null) {
                    body = typeof o.body === 'string' ? o.body : JSON.stringify(o.body);
                } else if (req && method !== 'GET' && method !== 'HEAD' && req.body) {
                    body = await req.clone().text();
                }

                var signal = o.signal || (req && req.signal);
                if (signal && signal.aborted) throw asAbortError();
                if (pendingCount >= 80) throw asTypeError('Too many pending requests');

                return new Promise(function(resolve, reject) {
                    var id = 'spl' + Date.now().toString(36) + (++seq).toString(36);
                    var entry = { resolve: resolve, reject: reject, signal: signal, url: url, onAbort: null, timer: 0 };

                    function cancel(error) {
                        if (!takePending(id)) return;
                        try { AndBridge.cancelFetch(id); } catch (e) {}
                        reject(error);
                    }

                    entry.onAbort = function() { cancel(asAbortError()); };
                    entry.timer = setTimeout(function() { cancel(asTypeError('Native request timed out')); }, 24000);
                    pending[id] = entry;
                    pendingCount++;

                    if (signal) {
                        signal.addEventListener('abort', entry.onAbort, { once: true });
                        if (signal.aborted) { entry.onAbort(); return; }
                    }

                    try {
                        AndBridge.nFetchAsync(id, url, JSON.stringify({ method: method, headers: headers, body: body }));
                    } catch (e) {
                        takePending(id);
                        reject(e);
                    }
                });
            };
        })();
    """
}
