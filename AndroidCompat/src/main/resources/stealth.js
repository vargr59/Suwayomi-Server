// Comprehensive browser stealth script for KCEF
// Patches all major fingerprinting vectors that Cloudflare Turnstile checks
// Based on puppeteer-extra-plugin-stealth evasions

(function() {
    'use strict';

    // 1. navigator.webdriver — remove automation flag
    if (navigator.webdriver === true) {
        delete Object.getPrototypeOf(navigator).webdriver;
    }
    Object.defineProperty(navigator, 'webdriver', {
        get: () => undefined,
        configurable: true
    });

    // 2. window.chrome — mock Chrome object
    if (!window.chrome) {
        Object.defineProperty(window, 'chrome', {
            writable: true,
            enumerable: true,
            configurable: false,
            value: {}
        });
    }

    // 3. chrome.app
    if (!('app' in window.chrome)) {
        window.chrome.app = {
            isInstalled: false,
            InstallState: { DISABLED: 'disabled', INSTALLED: 'installed', NOT_INSTALLED: 'not_installed' },
            RunningState: { CANNOT_RUN: 'cannot_run', READY_TO_RUN: 'ready_to_run', RUNNING: 'running' },
            get isInstalled() { return false; },
            getDetails: function() { return null; },
            getIsInstalled: function() { return false; },
            runningState: function() { return 'cannot_run'; }
        };
    }

    // 4. chrome.runtime — mock with minimal data
    if (!('runtime' in window.chrome)) {
        window.chrome.runtime = {
            OnInstalledReason: { CHROME_UPDATE: 'chrome_update', INSTALL: 'install', SHARED_MODULE_UPDATE: 'shared_module_update', UPDATE: 'update' },
            OnRestartRequiredReason: { APP_UPDATE: 'app_update', OS_UPDATE: 'os_update', PERIODIC: 'periodic' },
            PlatformArch: { ARM: 'arm', ARM64: 'arm64', MIPS: 'mips', MIPS64: 'mips64', X86_32: 'x86-32', X86_64: 'x86-64' },
            PlatformNaclArch: { ARM: 'arm', MIPS: 'mips', MIPS64: 'mips64', X86_32: 'x86-32', X86_64: 'x86-64' },
            PlatformOs: { ANDROID: 'android', CROS: 'cros', LINUX: 'linux', MAC: 'mac', OPENBSD: 'openbsd', WIN: 'win' },
            RequestUpdateCheckStatus: { NO_UPDATE: 'no_update', THROTTLED: 'throttled', UPDATE_AVAILABLE: 'update_available' },
            get id() { return undefined; },
            connect: null,
            sendMessage: null
        };
    }

    // 5. chrome.csi
    if (!('csi' in window.chrome)) {
        window.chrome.csi = function() {
            return {
                onloadT: Date.now(),
                startE: Date.now(),
                pageT: Math.random() * 1000 + 500,
                tran: 15
            };
        };
    }

    // 6. chrome.loadTimes
    if (!('loadTimes' in window.chrome)) {
        window.chrome.loadTimes = function() {
            return {
                commitLoadTime: Date.now() / 1000,
                connectionInfo: 'h2',
                finishDocumentLoadTime: Date.now() / 1000 + 0.1,
                finishLoadTime: Date.now() / 1000 + 0.2,
                firstPaintAfterLoadTime: 0,
                firstPaintTime: Date.now() / 1000 + 0.05,
                navigationType: 'Other',
                npnNegotiatedProtocol: 'h2',
                requestTime: Date.now() / 1000 - 0.5,
                startLoadTime: Date.now() / 1000 - 0.4,
                wasAlternateProtocolAvailable: false,
                wasFetchedViaSpdy: true,
                wasNpnNegotiated: true
            };
        };
    }

    // 7. navigator.plugins — fake Chrome PDF plugin array
    if (!navigator.plugins || navigator.plugins.length === 0) {
        var fakePluginData = [
            { name: 'Chrome PDF Plugin', filename: 'internal-pdf-viewer', description: 'Portable Document Format',
              mimeTypes: [{ type: 'application/x-google-chrome-pdf', suffixes: 'pdf', description: 'Portable Document Format' }] },
            { name: 'Chrome PDF Viewer', filename: 'mhjfbmdgcfjbbpaeojofohoefgiehjai', description: '',
              mimeTypes: [{ type: 'application/pdf', suffixes: 'pdf', description: '' }] },
            { name: 'Native Client', filename: 'internal-nacl-plugin', description: '',
              mimeTypes: [
                  { type: 'application/x-nacl', suffixes: '', description: 'Native Client Executable' },
                  { type: 'application/x-pnacl', suffixes: '', description: 'Portable Native Client Executable' }
              ] }
        ];

        var fakePlugins = [];
        var fakeMimeTypes = [];

        fakePluginData.forEach(function(pd) {
            var plugin = { name: pd.name, filename: pd.filename, description: pd.description, length: pd.mimeTypes.length };
            pd.mimeTypes.forEach(function(mt, i) {
                var mimeType = { type: mt.type, suffixes: mt.suffixes, description: mt.description, enabledPlugin: plugin };
                plugin[i] = mimeType;
                plugin[mt.type] = mimeType;
                fakeMimeTypes.push(mimeType);
            });
            fakePlugins.push(plugin);
        });

        Object.defineProperty(navigator, 'plugins', {
            get: function() {
                var arr = fakePlugins.slice();
                arr.item = function(i) { return this[i] || null; };
                arr.namedItem = function(name) { for (var i = 0; i < this.length; i++) { if (this[i].name === name) return this[i]; } return null; };
                arr.refresh = function() {};
                return arr;
            },
            configurable: true
        });

        Object.defineProperty(navigator, 'mimeTypes', {
            get: function() {
                var arr = fakeMimeTypes.slice();
                arr.item = function(i) { return this[i] || null; };
                arr.namedItem = function(name) { for (var i = 0; i < this.length; i++) { if (this[i].type === name) return this[i]; } return null; };
                return arr;
            },
            configurable: true
        });
    }

    // 8. navigator.languages
    if (!navigator.languages || navigator.languages.length === 0) {
        Object.defineProperty(navigator, 'languages', {
            get: function() { return ['fr-FR', 'fr', 'en-US', 'en']; },
            configurable: true
        });
    }

    // 9. navigator.vendor
    if (!navigator.vendor || navigator.vendor === '') {
        Object.defineProperty(navigator, 'vendor', {
            get: function() { return 'Google Inc.'; },
            configurable: true
        });
    }

    // 10. navigator.hardwareConcurrency
    if (!navigator.hardwareConcurrency || navigator.hardwareConcurrency < 2) {
        Object.defineProperty(navigator, 'hardwareConcurrency', {
            get: function() { return 4; },
            configurable: true
        });
    }

    // 11. navigator.deviceMemory
    if (!navigator.deviceMemory) {
        Object.defineProperty(navigator, 'deviceMemory', {
            get: function() { return 8; },
            configurable: true
        });
    }

    // 12. navigator.platform
    if (!navigator.platform || navigator.platform === '') {
        Object.defineProperty(navigator, 'platform', {
            get: function() { return 'Linux x86_64'; },
            configurable: true
        });
    }

    // 13. window.outerWidth / outerHeight — fix headless detection
    if (!window.outerWidth || window.outerWidth === 0) {
        Object.defineProperty(window, 'outerWidth', {
            get: function() { return window.innerWidth || 1280; },
            configurable: true
        });
    }
    if (!window.outerHeight || window.outerHeight === 0) {
        Object.defineProperty(window, 'outerHeight', {
            get: function() { return (window.innerHeight || 720) + 85; },
            configurable: true
        });
    }

    // 14. screen dimensions
    if (!window.screen || window.screen.width === 0) {
        Object.defineProperty(window.screen, 'width', { get: function() { return 1920; }, configurable: true });
        Object.defineProperty(window.screen, 'height', { get: function() { return 1080; }, configurable: true });
        Object.defineProperty(window.screen, 'availWidth', { get: function() { return 1920; }, configurable: true });
        Object.defineProperty(window.screen, 'availHeight', { get: function() { return 1040; }, configurable: true });
        Object.defineProperty(window.screen, 'colorDepth', { get: function() { return 24; }, configurable: true });
        Object.defineProperty(window.screen, 'pixelDepth', { get: function() { return 24; }, configurable: true });
    }

    // 15. Notification.permission — fix headless returning "denied"
    try {
        if (typeof Notification !== 'undefined' && Notification.permission === 'denied' && location.protocol === 'https:') {
            Object.defineProperty(Notification, 'permission', {
                get: function() { return 'default'; },
                configurable: true
            });
        }
    } catch(e) {}

    // 16. navigator.permissions.query — fix headless behavior
    try {
        var origQuery = navigator.permissions.query.bind(navigator.permissions);
        navigator.permissions.query = function(params) {
            if (params && params.name === 'notifications') {
                return Promise.resolve({ state: Notification.permission, onchange: null });
            }
            return origQuery(params);
        };
    } catch(e) {}

    // 17. WebGL vendor/renderer — hide SwiftShader
    try {
        var origGetParameter = WebGLRenderingContext.prototype.getParameter;
        WebGLRenderingContext.prototype.getParameter = function(param) {
            if (param === 37445) return 'Intel Inc.';
            if (param === 37446) return 'Intel Iris OpenGL Engine';
            return origGetParameter.call(this, param);
        };
        if (typeof WebGL2RenderingContext !== 'undefined') {
            var origGetParameter2 = WebGL2RenderingContext.prototype.getParameter;
            WebGL2RenderingContext.prototype.getParameter = function(param) {
                if (param === 37445) return 'Intel Inc.';
                if (param === 37446) return 'Intel Iris OpenGL Engine';
                return origGetParameter2.call(this, param);
            };
        }
    } catch(e) {}

    // 18. Fix toString of patched functions — prevent detection via Function.prototype.toString
    try {
        var nativeToString = Function.prototype.toString;
        var proxyToString = function() {
            if (this === navigator.permissions.query) return 'function query() { [native code] }';
            if (this === WebGLRenderingContext.prototype.getParameter) return 'function getParameter() { [native code] }';
            return nativeToString.call(this);
        };
        Function.prototype.toString = proxyToString;
        // Make toString itself look native
        var toStringString = 'function toString() { [native code] }';
        Function.prototype.toString = new Proxy(nativeToString, {
            apply: function(target, thisArg, args) {
                if (thisArg === Function.prototype.toString) return toStringString;
                if (thisArg === navigator.permissions.query) return 'function query() { [native code] }';
                try {
                    if (thisArg === WebGLRenderingContext.prototype.getParameter) return 'function getParameter() { [native code] }';
                } catch(e) {}
                return target.call(thisArg);
            }
        });
    } catch(e) {}

    // 19. iframe contentWindow — prevent detection via cross-frame checks
    try {
        Object.defineProperty(HTMLIFrameElement.prototype, 'contentWindow', {
            get: new Proxy(Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'contentWindow').get, {
                apply: function(target, thisArg, args) {
                    var iframe = thisArg;
                    var result = Reflect.apply(target, thisArg, args);
                    if (result) {
                        try {
                            // Only patch same-origin iframes
                            result.chrome;
                        } catch(e) {
                            // Cross-origin, can't patch
                        }
                    }
                    return result;
                }
            })
        });
    } catch(e) {}

    // 20. Disable automation-related CSS media query
    try {
        var origMatchMedia = window.matchMedia;
        window.matchMedia = function(query) {
            if (query === '(prefers-reduced-motion: reduce)') {
                return origMatchMedia.call(window, query);
            }
            return origMatchMedia.call(window, query);
        };
    } catch(e) {}

    // 21. navigator.connection — add if missing
    if (!navigator.connection) {
        Object.defineProperty(navigator, 'connection', {
            get: function() {
                return {
                    effectiveType: '4g',
                    rtt: 50,
                    downlink: 10,
                    saveData: false,
                    onchange: null,
                    addEventListener: function() {},
                    removeEventListener: function() {},
                    dispatchEvent: function() { return true; }
                };
            },
            configurable: true
        });
    }

    // 22. Performance.now timing resolution — ensure it's not too precise (suspicious in headless)
    // Not patching — just ensuring it exists

    // 23. Disable CDP Runtime domain leak detection
    // The sourceURL comment in evaluated scripts can reveal automation
    // This is handled by not adding sourceURL to our injected scripts

})();
