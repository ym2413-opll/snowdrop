(function () {
    var currentVideoId = null;
    var pendingVideoId = null;
    var player = null;
    var playerReady = false;
    var apiRequested = false;
    var apiReady = false;
    var userMuted = false;
    var hasUserInteracted = false;
    var audibleStarted = false;
    var lastState = 'idle';

    function loadYouTubeApi() {
        if (apiRequested) return;
        apiRequested = true;
        var prevReady = window.onYouTubeIframeAPIReady;
        window.onYouTubeIframeAPIReady = function () {
            apiReady = true;
            if (typeof prevReady === 'function') prevReady();
            ensurePlayer();
        };
        var tag = document.createElement('script');
        tag.src = 'https://www.youtube.com/iframe_api';
        var firstScript = document.getElementsByTagName('script')[0];
        if (firstScript && firstScript.parentNode) {
            firstScript.parentNode.insertBefore(tag, firstScript);
        } else {
            document.head.appendChild(tag);
        }
    }

    function applyPlaybackState(target) {
        if (!target || typeof target.playVideo !== 'function') return;
        try {
            target.setVolume(45);
            if (userMuted) {
                target.mute();
                audibleStarted = false;
                lastState = 'muted';
            } else if (hasUserInteracted) {
                target.unMute();
                target.playVideo();
                audibleStarted = true;
                lastState = 'playing';
            } else {
                target.mute();
                target.playVideo();
                audibleStarted = false;
                lastState = 'ready';
            }
        } catch (e) {}
    }

    function switchVideo(target, videoId) {
        if (!target || !videoId) return;
        currentVideoId = videoId;
        try {
            target.loadVideoById({
                videoId: videoId,
                startSeconds: 0
            });
            applyPlaybackState(target);
        } catch (e) {
            lastState = 'error';
        }
    }

    function ensurePlayer() {
        if (!apiReady || !window.YT || !window.YT.Player) return;
        var targetId = pendingVideoId || currentVideoId;
        if (!targetId) return;

        if (!player) {
            currentVideoId = targetId;
            playerReady = false;
            player = new window.YT.Player('bgm-player', {
                height: '1',
                width: '1',
                videoId: targetId,
                playerVars: {
                    autoplay: 1,
                    controls: 0,
                    disablekb: 1,
                    fs: 0,
                    loop: 1,
                    playlist: targetId,
                    playsinline: 1,
                    rel: 0
                },
                events: {
                    onReady: function (ev) {
                        playerReady = true;
                        if (pendingVideoId && pendingVideoId !== currentVideoId) {
                            switchVideo(ev.target, pendingVideoId);
                        } else {
                            applyPlaybackState(ev.target);
                        }
                    },
                    onStateChange: function (ev) {
                        // YT.PlayerState.ENDED === 0
                        if (ev.data === 0) {
                            try {
                                ev.target.playVideo();
                            } catch (e) {}
                        } else if (ev.data === 1) {
                            lastState = userMuted ? 'muted' : (audibleStarted ? 'playing' : 'ready');
                        }
                    },
                    onError: function () {
                        lastState = 'error';
                    }
                }
            });
        } else if (playerReady && currentVideoId !== targetId) {
            switchVideo(player, targetId);
        }
    }

    function onInteraction() {
        hasUserInteracted = true;
        if (!playerReady || !player || userMuted) return;
        var stillMuted = false;
        try {
            stillMuted = typeof player.isMuted === 'function' ? !!player.isMuted() : false;
        } catch (e) {}
        if (!audibleStarted || stillMuted) {
            applyPlaybackState(player);
        }
    }

    window.addEventListener('pointerdown', onInteraction, { passive: true });
    window.addEventListener('click', onInteraction, { passive: true });
    window.addEventListener('keydown', onInteraction, { passive: true });

    window.__snowdropBgm = {
        setVideo: function (videoId) {
            if (!videoId) return;
            pendingVideoId = videoId;
            loadYouTubeApi();
            ensurePlayer();
        },
        toggleMute: function () {
            hasUserInteracted = true;
            userMuted = !userMuted;
            if (playerReady && player) {
                applyPlaybackState(player);
            }
            return userMuted;
        },
        isMuted: function () {
            return userMuted;
        },
        getState: function () {
            return lastState;
        },
        currentVideo: function () {
            return currentVideoId || pendingVideoId || '';
        }
    };
})();
