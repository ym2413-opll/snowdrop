(function () {
    var rafId = 0;
    var lastLeft = '';
    var lastTop = '';
    var lastWidth = '';
    var lastHeight = '';

    function applyBounds(el, left, top, width, height) {
        if (!el) return;
        if (el.style.left !== left) el.style.left = left;
        if (el.style.top !== top) el.style.top = top;
        if (el.style.width !== width) el.style.width = width;
        if (el.style.height !== height) el.style.height = height;
    }

    function syncViewport() {
        rafId = 0;

        if (window.scrollX !== 0 || window.scrollY !== 0) {
            window.scrollTo(0, 0);
        }

        var root = document.getElementById('compose-root');
        var overlay = document.getElementById('dom-overlay');
        var vv = window.visualViewport;

        var leftPx = vv ? Math.max(0, Math.round(vv.offsetLeft)) : 0;
        var topPx = vv ? Math.max(0, Math.round(vv.offsetTop)) : 0;
        var widthPx = vv ? Math.round(vv.width) : window.innerWidth;
        var heightPx = vv ? Math.round(vv.height) : window.innerHeight;

        if (widthPx <= 0 || heightPx <= 0) return;

        var left = leftPx + 'px';
        var top = topPx + 'px';
        var width = widthPx + 'px';
        var height = heightPx + 'px';

        if (left === lastLeft && top === lastTop && width === lastWidth && height === lastHeight) {
            return;
        }
        lastLeft = left;
        lastTop = top;
        lastWidth = width;
        lastHeight = height;

        applyBounds(root, left, top, width, height);
        applyBounds(overlay, left, top, width, height);
    }

    function scheduleSync() {
        if (rafId) return;
        rafId = window.requestAnimationFrame(syncViewport);
    }

    if (window.visualViewport) {
        window.visualViewport.addEventListener('resize', scheduleSync);
        window.visualViewport.addEventListener('scroll', scheduleSync);
    }
    window.addEventListener('resize', scheduleSync);
    window.addEventListener('orientationchange', function () {
        setTimeout(scheduleSync, 100);
        setTimeout(scheduleSync, 300);
    });
    document.addEventListener('focusin', function () {
        scheduleSync();
        setTimeout(scheduleSync, 80);
        setTimeout(scheduleSync, 300);
    });
    document.addEventListener('focusout', function () {
        scheduleSync();
        setTimeout(scheduleSync, 80);
        setTimeout(scheduleSync, 300);
    });

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', syncViewport);
    } else {
        syncViewport();
    }
})();
