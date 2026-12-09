(function () {
    function hashSeed(str) {
        var h = 2166136261;
        for (var i = 0; i < str.length; i++) {
            h ^= str.charCodeAt(i);
            h = Math.imul(h, 16777619);
        }
        return (h >>> 0) || 1;
    }

    function createRng(seed) {
        var state = seed >>> 0;
        return function () {
            state = (Math.imul(1664525, state) + 1013904223) >>> 0;
            return state / 4294967296;
        };
    }

    function hexToRgba(hex, alpha) {
        var clean = String(hex || '#000000').replace('#', '');
        if (clean.length !== 6) return 'rgba(0,0,0,' + alpha + ')';
        var r = parseInt(clean.slice(0, 2), 16);
        var g = parseInt(clean.slice(2, 4), 16);
        var b = parseInt(clean.slice(4, 6), 16);
        return 'rgba(' + r + ',' + g + ',' + b + ',' + alpha + ')';
    }

    function drawRoundRectPath(ctx, x, y, w, h, r) {
        var radius = Math.min(r, w / 2, h / 2);
        ctx.beginPath();
        ctx.moveTo(x + radius, y);
        ctx.lineTo(x + w - radius, y);
        ctx.quadraticCurveTo(x + w, y, x + w, y + radius);
        ctx.lineTo(x + w, y + h - radius);
        ctx.quadraticCurveTo(x + w, y + h, x + w - radius, y + h);
        ctx.lineTo(x + radius, y + h);
        ctx.quadraticCurveTo(x, y + h, x, y + h - radius);
        ctx.lineTo(x, y + radius);
        ctx.quadraticCurveTo(x, y, x + radius, y);
        ctx.closePath();
    }

    function wrapText(ctx, text, maxWidth) {
        var paragraphs = String(text || '').split('\n');
        var lines = [];
        for (var p = 0; p < paragraphs.length; p++) {
            var para = paragraphs[p];
            if (para.length === 0) {
                lines.push('');
                continue;
            }
            var current = '';
            for (var i = 0; i < para.length; i++) {
                var ch = para.charAt(i);
                var next = current + ch;
                if (current.length > 0 && ctx.measureText(next).width > maxWidth) {
                    lines.push(current);
                    current = ch === ' ' ? '' : ch;
                } else {
                    current = next;
                }
            }
            if (current.length > 0) {
                lines.push(current);
            }
        }
        return lines;
    }

    function buildCardFontSpec(weight, sizePx, card) {
        var spec = weight + ' ' + sizePx + 'px "' + card.fontFamily + '"';
        if (card.jpFontFamily) {
            spec += ', "' + card.jpFontFamily + '"';
        }
        return spec + ', "PretendardJP", sans-serif';
    }

    function preloadFonts(cards) {
        if (!document.fonts || typeof document.fonts.load !== 'function') {
            return Promise.resolve();
        }
        var seen = {};
        var loads = [
            document.fonts.load('400 16px "PretendardJP"').catch(function () {}),
            document.fonts.load('700 20px "PretendardJP"').catch(function () {})
        ];
        for (var i = 0; i < cards.length; i++) {
            var fam = cards[i].fontFamily;
            if (fam && !seen[fam]) {
                seen[fam] = true;
                loads.push(document.fonts.load('700 24px "' + fam + '"').catch(function () {}));
                loads.push(document.fonts.load('400 24px "' + fam + '"').catch(function () {}));
            }
            var jpFam = cards[i].jpFontFamily;
            if (jpFam && !seen[jpFam]) {
                seen[jpFam] = true;
                loads.push(document.fonts.load('700 24px "' + jpFam + '"').catch(function () {}));
                loads.push(document.fonts.load('400 24px "' + jpFam + '"').catch(function () {}));
            }
        }
        return Promise.all(loads).then(function () {
            return document.fonts.ready ? document.fonts.ready.catch(function () {}) : undefined;
        });
    }

    function triggerDownloadFromCanvas(canvas, filename) {
        return new Promise(function (resolve, reject) {
            var safeName = filename || 'snowdrop-paper.png';
            function finishWithUrl(url, shouldRevoke) {
                try {
                    var a = document.createElement('a');
                    a.href = url;
                    a.download = safeName;
                    document.body.appendChild(a);
                    a.click();
                    document.body.removeChild(a);
                    if (shouldRevoke) {
                        setTimeout(function () { URL.revokeObjectURL(url); }, 1500);
                    }
                    resolve(true);
                } catch (err) {
                    reject(err);
                }
            }

            if (typeof canvas.toBlob === 'function') {
                canvas.toBlob(function (blob) {
                    if (blob) {
                        finishWithUrl(URL.createObjectURL(blob), true);
                    } else {
                        try {
                            finishWithUrl(canvas.toDataURL('image/png'), false);
                        } catch (err) {
                            reject(err);
                        }
                    }
                }, 'image/png');
            } else {
                try {
                    finishWithUrl(canvas.toDataURL('image/png'), false);
                } catch (err) {
                    reject(err);
                }
            }
        });
    }

    function drawFivePointStar(ctx, cx, cy, outerR, innerR, color) {
        ctx.beginPath();
        for (var i = 0; i < 10; i++) {
            var angle = -Math.PI / 2 + (i * Math.PI) / 5;
            var r = i % 2 === 0 ? outerR : innerR;
            var x = cx + Math.cos(angle) * r;
            var y = cy + Math.sin(angle) * r;
            if (i === 0) ctx.moveTo(x, y);
            else ctx.lineTo(x, y);
        }
        ctx.closePath();
        ctx.fillStyle = color;
        ctx.fill();
    }

    function drawWinterNightBackground(ctx, width, height, seedStr) {
        var rng = createRng(hashSeed(String(seedStr || 'snowdrop-bg')));

        // 1. Deep starry night sky (4-stop gradient matching WinterNightScene)
        var skyGrad = ctx.createLinearGradient(0, 0, 0, height);
        skyGrad.addColorStop(0.0, '#050A18');
        skyGrad.addColorStop(0.33, '#0C1A34');
        skyGrad.addColorStop(0.68, '#172C50');
        skyGrad.addColorStop(1.0, '#203A63');
        ctx.fillStyle = skyGrad;
        ctx.fillRect(0, 0, width, height);

        // 2. Subtle crescent moon & aura at top-right
        var moonX = width * 0.86;
        var moonY = Math.min(height * 0.16, 108);
        var moonAura = ctx.createRadialGradient(moonX, moonY, 0, moonX, moonY, 120);
        moonAura.addColorStop(0.0, 'rgba(255, 243, 209, 0.20)');
        moonAura.addColorStop(0.45, 'rgba(217, 233, 255, 0.08)');
        moonAura.addColorStop(1.0, 'rgba(217, 233, 255, 0.0)');
        ctx.fillStyle = moonAura;
        ctx.beginPath();
        ctx.arc(moonX, moonY, 120, 0, Math.PI * 2);
        ctx.fill();

        ctx.fillStyle = '#FDF5D9';
        ctx.beginPath();
        ctx.arc(moonX, moonY, 18, 0, Math.PI * 2);
        ctx.fill();

        ctx.fillStyle = '#0D1D3A';
        ctx.beginPath();
        ctx.arc(moonX - 7, moonY - 4, 15, 0, Math.PI * 2);
        ctx.fill();

        // 3. Twinkling stars distributed across the sky
        var starCount = Math.min(320, Math.max(28, Math.round((width * height) / 18000)));
        for (var s = 0; s < starCount; s++) {
            var sx = (0.04 + rng() * 0.92) * width;
            var sy = (0.03 + rng() * 0.82) * height;
            var sr = 1.2 + rng() * 1.9;
            var warm = s % 4 === 0;
            var twinkle = 0.45 + rng() * 0.55;
            var rgb = warm ? '255, 242, 198' : '231, 242, 255';

            ctx.fillStyle = 'rgba(' + rgb + ', ' + (twinkle * 0.25).toFixed(3) + ')';
            ctx.beginPath();
            ctx.arc(sx, sy, sr * 2.8, 0, Math.PI * 2);
            ctx.fill();

            ctx.fillStyle = 'rgba(' + rgb + ', ' + twinkle.toFixed(3) + ')';
            ctx.beginPath();
            ctx.arc(sx, sy, sr, 0, Math.PI * 2);
            ctx.fill();
        }

        // 4. Snow-covered hills at bottom
        var groundTopY = height - Math.min(height * 0.18, Math.max(96, height * 0.08));

        ctx.beginPath();
        ctx.moveTo(0, groundTopY + 18);
        ctx.bezierCurveTo(width * 0.22, groundTopY - 24, width * 0.48, groundTopY + 12, width * 0.72, groundTopY - 14);
        ctx.bezierCurveTo(width * 0.86, groundTopY - 26, width * 0.95, groundTopY - 10, width, groundTopY + 4);
        ctx.lineTo(width, height);
        ctx.lineTo(0, height);
        ctx.closePath();
        var backHillGrad = ctx.createLinearGradient(0, groundTopY - 30, 0, height);
        backHillGrad.addColorStop(0, '#DCEAF9');
        backHillGrad.addColorStop(1, '#BFD6EE');
        ctx.fillStyle = backHillGrad;
        ctx.fill();

        ctx.beginPath();
        ctx.moveTo(0, groundTopY + 8);
        ctx.bezierCurveTo(width * 0.25, groundTopY + 34, width * 0.52, groundTopY - 12, width * 0.80, groundTopY + 18);
        ctx.bezierCurveTo(width * 0.92, groundTopY + 26, width * 0.97, groundTopY + 14, width, groundTopY + 12);
        ctx.lineTo(width, height);
        ctx.lineTo(0, height);
        ctx.closePath();
        var frontHillGrad = ctx.createLinearGradient(0, groundTopY - 14, 0, height);
        frontHillGrad.addColorStop(0, '#F6FAFF');
        frontHillGrad.addColorStop(1, '#DFECFA');
        ctx.fillStyle = frontHillGrad;
        ctx.fill();

        // 5. Centered Christmas pine tree on the snow hill
        var treeHeight = Math.min(height * 0.45, Math.max(200, width * 0.35));
        var treeWidth = Math.min(treeHeight * 0.80, width * 0.62);
        var treeCenterX = width * 0.5;
        var treeTopY = groundTopY - treeHeight + 18;

        // Soft snow shadow
        ctx.fillStyle = 'rgba(118, 150, 186, 0.20)';
        ctx.beginPath();
        ctx.ellipse(treeCenterX, treeTopY + treeHeight, treeWidth * 0.34, 10, 0, 0, Math.PI * 2);
        ctx.fill();

        // Trunk
        var trunkW = treeWidth * 0.13;
        var trunkH = treeHeight * 0.14;
        ctx.fillStyle = '#4E301F';
        ctx.fillRect(treeCenterX - trunkW / 2, treeTopY + treeHeight - trunkH, trunkW, trunkH);

        // 4 pine tiers with snow rims
        for (var t = 3; t >= 0; t--) {
            var yTop = treeTopY + treeHeight * (t * 0.18);
            var yBottom = treeTopY + treeHeight * (0.33 + t * 0.19);
            var halfW = treeWidth * (0.21 + t * 0.095);

            ctx.beginPath();
            ctx.moveTo(treeCenterX, yTop);
            ctx.lineTo(treeCenterX + halfW, yBottom);
            ctx.quadraticCurveTo(treeCenterX + halfW * 0.45, yBottom + 10, treeCenterX, yBottom + 4);
            ctx.quadraticCurveTo(treeCenterX - halfW * 0.45, yBottom + 10, treeCenterX - halfW, yBottom);
            ctx.closePath();
            var tierGrad = ctx.createLinearGradient(0, yTop, 0, yBottom + 10);
            tierGrad.addColorStop(0, '#216445');
            tierGrad.addColorStop(1, '#13442E');
            ctx.fillStyle = tierGrad;
            ctx.fill();

            ctx.beginPath();
            ctx.moveTo(treeCenterX - halfW * 0.96, yBottom - 2);
            ctx.quadraticCurveTo(treeCenterX - halfW * 0.45, yBottom + 9, treeCenterX, yBottom + 3);
            ctx.quadraticCurveTo(treeCenterX + halfW * 0.45, yBottom + 9, treeCenterX + halfW * 0.96, yBottom - 2);
            ctx.quadraticCurveTo(treeCenterX + halfW * 0.45, yBottom + 4, treeCenterX, yBottom - 1);
            ctx.quadraticCurveTo(treeCenterX - halfW * 0.45, yBottom + 4, treeCenterX - halfW * 0.96, yBottom - 2);
            ctx.closePath();
            ctx.fillStyle = 'rgba(234, 244, 255, 0.86)';
            ctx.fill();
        }

        // Fairy lights on tree
        var lightPalette = ['255, 224, 130', '255, 158, 158', '158, 230, 255', '255, 243, 184'];
        for (var l = 0; l < 22; l++) {
            var row = Math.floor(l / 4);
            var lyFrac = Math.min(0.83, Math.max(0.16, 0.20 + row * 0.12 + rng() * 0.05));
            var maxHalf = (lyFrac - 0.08) * 0.62;
            var lx = treeCenterX + ((rng() * 2 - 1) * maxHalf) * treeWidth;
            var ly = treeTopY + lyFrac * treeHeight;
            var lRgb = lightPalette[l % lightPalette.length];
            var pulse = 0.55 + rng() * 0.45;

            ctx.fillStyle = 'rgba(' + lRgb + ', ' + (pulse * 0.35).toFixed(3) + ')';
            ctx.beginPath();
            ctx.arc(lx, ly, 8, 0, Math.PI * 2);
            ctx.fill();

            ctx.fillStyle = 'rgba(' + lRgb + ', ' + (0.7 + 0.3 * pulse).toFixed(3) + ')';
            ctx.beginPath();
            ctx.arc(lx, ly, 2.8, 0, Math.PI * 2);
            ctx.fill();
        }

        // Golden star on tree top
        var starX = treeCenterX;
        var starY = treeTopY - 4;
        var starGlow = ctx.createRadialGradient(starX, starY, 0, starX, starY, 28);
        starGlow.addColorStop(0, 'rgba(255, 226, 122, 0.42)');
        starGlow.addColorStop(1, 'rgba(255, 226, 122, 0)');
        ctx.fillStyle = starGlow;
        ctx.beginPath();
        ctx.arc(starX, starY, 28, 0, Math.PI * 2);
        ctx.fill();
        drawFivePointStar(ctx, starX, starY, 13, 5.5, '#FFDF73');

        // 6. Falling snowflakes
        var flakeCount = Math.min(420, Math.max(48, Math.round((width * height) / 12000)));
        for (var f = 0; f < flakeCount; f++) {
            var fg = f % 3 === 0;
            var fx = rng() * width;
            var fy = rng() * height;
            var fr = fg ? (2.2 + rng() * 2.0) : (1.1 + rng() * 1.3);
            var falpha = fg ? 0.82 : 0.48;
            ctx.fillStyle = 'rgba(255, 255, 255, ' + falpha + ')';
            ctx.beginPath();
            ctx.arc(fx, fy, fr, 0, Math.PI * 2);
            ctx.fill();
        }
    }

    function groupCardUnits(cards) {
        var units = [];
        var current = null;
        for (var i = 0; i < cards.length; i++) {
            var card = cards[i];
            if (card.isReply && current) {
                current.push(card);
            } else {
                current = [card];
                units.push(current);
            }
        }
        return units;
    }

    function measureUnitAtWidth(mCtx, unitCards, unitWidth, cardPadX, cardPadTop, cardPadBottom, replyIndent, replyGap) {
        var measured = [];
        var yOffset = 0;

        for (var i = 0; i < unitCards.length; i++) {
            var card = unitCards[i];
            var isReply = Boolean(card.isReply);
            var localX = isReply ? replyIndent : 0;
            var cardW = Math.max(160, unitWidth - localX);
            var innerW = Math.max(80, cardW - cardPadX * 2);

            var bodyFontSize = isReply ? 22 : 24;
            var bodyLineHeight = isReply ? 32 : 35;
            var headerFontSize = isReply ? 18 : 20;
            var footerFontSize = isReply ? 17 : 19;
            var fontSpec = buildCardFontSpec(700, bodyFontSize, card);

            var yInside = cardPadTop;
            var quoteLines = [];
            if (card.quoteHeader) {
                mCtx.font = '600 12px "PretendardJP", sans-serif';
                quoteLines = wrapText(mCtx, card.quoteHeader, innerW);
                yInside += quoteLines.length * 18 + 6;
            }

            yInside += headerFontSize + 12;

            mCtx.font = fontSpec;
            var bodyLines = wrapText(mCtx, card.content, innerW);
            if (bodyLines.length === 0) bodyLines = [''];
            yInside += bodyLines.length * bodyLineHeight + 14;

            yInside += Math.max(footerFontSize, 14) + cardPadBottom;

            if (i > 0) {
                yOffset += replyGap;
            }

            measured.push({
                card: card,
                localX: localX,
                localY: yOffset,
                w: cardW,
                h: yInside,
                innerW: innerW,
                isReply: isReply,
                bodyFontSize: bodyFontSize,
                bodyLineHeight: bodyLineHeight,
                headerFontSize: headerFontSize,
                footerFontSize: footerFontSize,
                quoteLines: quoteLines,
                bodyLines: bodyLines
            });

            yOffset += yInside;
        }

        return {
            cards: measured,
            height: yOffset
        };
    }

    function placeMasonry(measuredUnits, numCols, colW, colGap, rowGap, startY, outerPad) {
        var colHeights = [];
        for (var c = 0; c < numCols; c++) {
            colHeights.push(startY);
        }

        var placed = [];
        var maxBottom = startY;

        for (var u = 0; u < measuredUnits.length; u++) {
            var unit = measuredUnits[u];
            var bestCol = 0;
            for (var k = 1; k < numCols; k++) {
                if (colHeights[k] < colHeights[bestCol]) {
                    bestCol = k;
                }
            }

            var unitX = outerPad + bestCol * (colW + colGap);
            var unitY = colHeights[bestCol] + (colHeights[bestCol] > startY ? rowGap : 0);

            for (var j = 0; j < unit.cards.length; j++) {
                var mc = unit.cards[j];
                placed.push({
                    card: mc.card,
                    x: unitX + mc.localX,
                    y: unitY + mc.localY,
                    w: mc.w,
                    h: mc.h,
                    innerW: mc.innerW,
                    isReply: mc.isReply,
                    bodyFontSize: mc.bodyFontSize,
                    bodyLineHeight: mc.bodyLineHeight,
                    headerFontSize: mc.headerFontSize,
                    footerFontSize: mc.footerFontSize,
                    quoteLines: mc.quoteLines,
                    bodyLines: mc.bodyLines
                });
            }

            var unitBottom = unitY + unit.height;
            colHeights[bestCol] = unitBottom;
            if (unitBottom > maxBottom) {
                maxBottom = unitBottom;
            }
        }

        var logicalWidth = outerPad * 2 + numCols * colW + (numCols - 1) * colGap;
        return {
            layouts: placed,
            logicalWidth: logicalWidth,
            maxBottom: maxBottom
        };
    }

    function renderAndDownload(payload) {
        var cards = Array.isArray(payload.cards) ? payload.cards : [];
        if (cards.length === 0) {
            return Promise.resolve(false);
        }

        var outerPad = 32;
        var outerBottomPad = 64;
        var replyIndent = 26;
        var replyGap = 10;
        var cardPadX = 24;
        var cardPadTop = 22;
        var cardPadBottom = 20;

        var measureCanvas = document.createElement('canvas');
        var mCtx = measureCanvas.getContext('2d');

        var hasTitle = Boolean(payload.title);
        var hasSubtitle = Boolean(payload.subtitle);
        var headerBlockHeight = 0;
        if (hasTitle) headerBlockHeight += 32;
        if (hasSubtitle) headerBlockHeight += 22;
        if (hasTitle || hasSubtitle) headerBlockHeight += 18;

        var startY = outerPad + headerBlockHeight;
        var units = groupCardUnits(cards);

        var logicalWidth;
        var totalHeight;
        var layouts = [];

        if (units.length === 1 && !hasTitle && !hasSubtitle) {
            // Single card (or single note+reply pair): pick card width yielding aspect ratio closest to 1:1
            var candidates = [420, 480, 560, 640, 740, 860, 980];
            var bestSingle = null;
            var bestSingleScore = Infinity;

            for (var ci = 0; ci < candidates.length; ci++) {
                var cw = candidates[ci];
                var mu = measureUnitAtWidth(mCtx, units[0], cw, cardPadX, cardPadTop, cardPadBottom, replyIndent, replyGap);
                var wCand = cw + outerPad * 2;
                var hCand = Math.max(startY + mu.height + outerBottomPad, Math.round(wCand * 0.90));
                var score = Math.abs(Math.log(wCand / hCand));
                if (score < bestSingleScore) {
                    bestSingleScore = score;
                    bestSingle = {
                        unit: mu,
                        logicalWidth: wCand,
                        totalHeight: hCand,
                        contentHeight: startY + mu.height + outerBottomPad
                    };
                }
            }

            logicalWidth = bestSingle.logicalWidth;
            totalHeight = bestSingle.totalHeight;
            var extraY = Math.max(0, Math.floor((totalHeight - bestSingle.contentHeight) * 0.42));
            for (var si = 0; si < bestSingle.unit.cards.length; si++) {
                var sc = bestSingle.unit.cards[si];
                layouts.push({
                    card: sc.card,
                    x: outerPad + sc.localX,
                    y: startY + extraY + sc.localY,
                    w: sc.w,
                    h: sc.h,
                    innerW: sc.innerW,
                    isReply: sc.isReply,
                    bodyFontSize: sc.bodyFontSize,
                    bodyLineHeight: sc.bodyLineHeight,
                    headerFontSize: sc.headerFontSize,
                    footerFontSize: sc.footerFontSize,
                    quoteLines: sc.quoteLines,
                    bodyLines: sc.bodyLines
                });
            }
        } else {
            // Multiple cards: adaptive masonry columns targeting ~1:1 aspect ratio
            var colW = 460;
            var colGap = 20;
            var rowGap = 18;
            var measuredUnits = [];
            var totalUnitHeight = 0;
            for (var ui = 0; ui < units.length; ui++) {
                var measuredUnit = measureUnitAtWidth(mCtx, units[ui], colW, cardPadX, cardPadTop, cardPadBottom, replyIndent, replyGap);
                measuredUnits.push(measuredUnit);
                totalUnitHeight += measuredUnit.height + rowGap;
            }

            var estCols = Math.max(1, Math.min(units.length, Math.round(Math.sqrt(totalUnitHeight / (colW + colGap)))));
            var minCols = Math.max(1, estCols - 2);
            var maxCols = Math.min(units.length, estCols + 2);

            var bestGrid = null;
            var bestGridScore = Infinity;
            for (var nc = minCols; nc <= maxCols; nc++) {
                var grid = placeMasonry(measuredUnits, nc, colW, colGap, rowGap, startY, outerPad);
                var gridH = grid.maxBottom + outerBottomPad;
                if (gridH < grid.logicalWidth * 0.85) {
                    gridH = Math.round(grid.logicalWidth * 0.88);
                }
                var gridScore = Math.abs(Math.log(grid.logicalWidth / gridH));
                if (gridScore < bestGridScore) {
                    bestGridScore = gridScore;
                    bestGrid = {
                        layouts: grid.layouts,
                        logicalWidth: grid.logicalWidth,
                        totalHeight: gridH
                    };
                }
            }

            logicalWidth = bestGrid.logicalWidth;
            totalHeight = bestGrid.totalHeight;
            layouts = bestGrid.layouts;
        }

        // Scale safely within browser canvas dimension & pixel area limits (supports up to 4096 notes)
        var isMobile = typeof navigator !== 'undefined' && /Mobi|Android|iPhone|iPad|iPod/i.test(navigator.userAgent || '');
        var maxDim = 16000;
        var maxArea = isMobile ? 16000000 : 64000000;
        var scale = Math.min(
            2,
            maxDim / Math.max(1, logicalWidth, totalHeight),
            Math.sqrt(maxArea / Math.max(1, logicalWidth * totalHeight))
        );
        scale = Math.max(0.15, scale);

        var canvas = document.createElement('canvas');
        canvas.width = Math.max(1, Math.round(logicalWidth * scale));
        canvas.height = Math.max(1, Math.round(totalHeight * scale));
        var ctx = canvas.getContext('2d');
        ctx.scale(canvas.width / logicalWidth, canvas.height / totalHeight);

        // Background matching WinterNightScene
        drawWinterNightBackground(ctx, logicalWidth, totalHeight, payload.filename || 'snowdrop');

        // Optional title / subtitle
        var titleY = outerPad;
        if (hasTitle) {
            ctx.fillStyle = '#F5F9FF';
            ctx.font = '700 22px "PretendardJP", sans-serif';
            ctx.textBaseline = 'top';
            ctx.textAlign = 'left';
            ctx.fillText(payload.title, outerPad, titleY);
            titleY += 32;
        }
        if (hasSubtitle) {
            ctx.fillStyle = '#9CB8D9';
            ctx.font = '400 13px "PretendardJP", sans-serif';
            ctx.textBaseline = 'top';
            ctx.textAlign = 'left';
            ctx.fillText(payload.subtitle, outerPad, titleY);
        }

        // Draw each PaperSurface card
        for (var k = 0; k < layouts.length; k++) {
            var item = layouts[k];
            var c = item.card;
            var x = item.x;
            var y = item.y;
            var w = item.w;
            var h = item.h;

            ctx.save();
            drawRoundRectPath(ctx, x, y, w, h, 16);
            ctx.fillStyle = c.backgroundHex;
            ctx.fill();
            ctx.clip();

            // Subtle radial vignette
            var cx = x + w * 0.5;
            var cy = y + h * 0.45;
            var rad = Math.max(w, h) * 0.78;
            var vig = ctx.createRadialGradient(cx, cy, 0, cx, cy, rad);
            vig.addColorStop(0, c.isLight ? 'rgba(255,255,255,0.25)' : 'rgba(255,255,255,0.06)');
            vig.addColorStop(0.55, 'rgba(0,0,0,0)');
            vig.addColorStop(1, c.isLight ? 'rgba(0,0,0,0.08)' : 'rgba(0,0,0,0.22)');
            ctx.fillStyle = vig;
            ctx.fillRect(x, y, w, h);

            // Deterministic paper fibers
            var rng = createRng(hashSeed(String(c.id || k)));
            ctx.lineWidth = 0.85;
            for (var f = 0; f < 140; f++) {
                var fx = x + rng() * w;
                var fy = y + rng() * h;
                var flen = 2.0 + rng() * 7.5;
                var fang = rng() * Math.PI;
                var falpha = 0.03 + rng() * 0.055;
                ctx.strokeStyle = (f % 2 === 0)
                    ? 'rgba(0,0,0,' + falpha + ')'
                    : 'rgba(255,255,255,' + falpha + ')';
                ctx.beginPath();
                ctx.moveTo(fx, fy);
                ctx.lineTo(fx + Math.cos(fang) * flen, fy + Math.sin(fang) * flen);
                ctx.stroke();
            }

            // Faint ruled stationery lines
            ctx.strokeStyle = hexToRgba(c.textHex, c.isLight ? 0.075 : 0.065);
            ctx.lineWidth = 0.8;
            var lineSpacing = 32;
            for (var ly = y + 54; ly < y + h - 26; ly += lineSpacing) {
                ctx.beginPath();
                ctx.moveTo(x + 18, ly);
                ctx.lineTo(x + w - 18, ly);
                ctx.stroke();
            }

            // Inner double stationery frame
            var inset = 7;
            drawRoundRectPath(ctx, x + inset, y + inset, w - inset * 2, h - inset * 2, 11);
            ctx.strokeStyle = hexToRgba(c.borderHex, 0.48);
            ctx.lineWidth = 0.9;
            ctx.stroke();

            // Corner accent dots
            var dotOffset = 14;
            var corners = [
                [x + dotOffset, y + dotOffset],
                [x + w - dotOffset, y + dotOffset],
                [x + dotOffset, y + h - dotOffset],
                [x + w - dotOffset, y + h - dotOffset]
            ];
            ctx.fillStyle = hexToRgba(c.accentHex, 0.45);
            for (var d = 0; d < corners.length; d++) {
                ctx.beginPath();
                ctx.arc(corners[d][0], corners[d][1], 2, 0, Math.PI * 2);
                ctx.fill();
            }

            ctx.restore();

            // Outer border
            drawRoundRectPath(ctx, x, y, w, h, 16);
            ctx.strokeStyle = c.borderHex;
            ctx.lineWidth = 1.5;
            ctx.stroke();

            // Text content
            var ty = y + cardPadTop;
            var tx = x + cardPadX;

            if (item.quoteLines.length > 0) {
                ctx.fillStyle = hexToRgba(c.textHex, 0.62);
                ctx.font = '600 12px "PretendardJP", sans-serif';
                ctx.textBaseline = 'top';
                ctx.textAlign = 'left';
                for (var q = 0; q < item.quoteLines.length; q++) {
                    ctx.fillText(item.quoteLines[q], tx, ty);
                    ty += 18;
                }
                ty += 6;
            }

            // Header
            ctx.fillStyle = c.accentHex;
            ctx.font = buildCardFontSpec(700, item.headerFontSize, c);
            ctx.textBaseline = 'top';
            ctx.textAlign = 'left';
            ctx.fillText(c.header || '', tx, ty);
            ty += item.headerFontSize + 12;

            // Body
            ctx.fillStyle = c.textHex;
            ctx.font = buildCardFontSpec(700, item.bodyFontSize, c);
            ctx.textBaseline = 'top';
            ctx.textAlign = 'left';
            for (var b = 0; b < item.bodyLines.length; b++) {
                ctx.fillText(item.bodyLines[b], tx, ty);
                ty += item.bodyLineHeight;
            }
            ty += 14;

            // Footer: ID on left, sender on right
            ctx.fillStyle = hexToRgba(c.textHex, 0.42);
            ctx.font = '400 10px "PretendardJP", sans-serif';
            ctx.textBaseline = 'middle';
            ctx.textAlign = 'left';
            ctx.fillText(c.id || '', tx, ty + item.footerFontSize * 0.5);

            if (c.footerRight) {
                ctx.fillStyle = c.accentHex;
                ctx.font = buildCardFontSpec(700, item.footerFontSize, c);
                ctx.textBaseline = 'middle';
                ctx.textAlign = 'right';
                ctx.fillText(c.footerRight, x + w - cardPadX, ty + item.footerFontSize * 0.5);
            }
        }

        return triggerDownloadFromCanvas(canvas, payload.filename);
    }

    window.__snowdropExport = {
        exportCards: function (payloadJson) {
            var payload;
            try {
                payload = JSON.parse(payloadJson);
            } catch (err) {
                return Promise.reject(err);
            }
            var cards = Array.isArray(payload.cards) ? payload.cards : [];
            return preloadFonts(cards).then(function () {
                return renderAndDownload(payload);
            });
        }
    };
})();
