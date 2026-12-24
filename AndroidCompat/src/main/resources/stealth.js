// Minimal, consistency-preserving patches for the embedded Chromium.
// Only fills gaps that a normal desktop Chrome never has; never spoofs values the
// engine already reports, since Cloudflare flags any mismatch with the real fingerprint.
(function () {
    'use strict';
    try {
        if (navigator.webdriver) {
            Object.defineProperty(Object.getPrototypeOf(navigator), 'webdriver', {
                get: function () { return false; },
                configurable: true
            });
        }
    } catch (e) {}

    try {
        if (!window.chrome) {
            Object.defineProperty(window, 'chrome', { writable: true, enumerable: true, configurable: false, value: {} });
        }
        if (!('app' in window.chrome)) {
            window.chrome.app = {
                isInstalled: false,
                InstallState: { DISABLED: 'disabled', INSTALLED: 'installed', NOT_INSTALLED: 'not_installed' },
                RunningState: { CANNOT_RUN: 'cannot_run', READY_TO_RUN: 'ready_to_run', RUNNING: 'running' },
                getDetails: function () { return null; },
                getIsInstalled: function () { return false; },
                runningState: function () { return 'cannot_run'; }
            };
        }
    } catch (e) {}

    try {
        if (!window.outerWidth || !window.outerHeight) {
            Object.defineProperty(window, 'outerWidth', { get: function () { return window.innerWidth; }, configurable: true });
            Object.defineProperty(window, 'outerHeight', { get: function () { return window.innerHeight + 85; }, configurable: true });
        }
    } catch (e) {}
})();
