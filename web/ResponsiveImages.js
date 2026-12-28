// Responsive image candidates can be larger than the preview WebKit selects
// for a small card. Keep the site's source order and validate every address.
const imageSets = ['data-srcset', 'data-lazy-srcset', 'data-original-srcset', 'srcset'];
function responsiveImage(img, accept, largest) {
    'use strict';
    const picture = img.parentElement?.tagName === 'PICTURE' && img.parentElement;
    if (!picture && !imageSets.some(key => img.hasAttribute(key))) return null;

    function choose(element) {
        for (const key of imageSets) {
            const entries = element.getAttribute(key)?.trim();
            if (!entries) continue;
            let best = null;
            // Commas can occur inside an image URL, including crop parameters.
            for (const match of entries.matchAll(/(?:^|,\s*)(\S+)\s+(\d+(?:\.\d+)?)[wx]\s*(?=,|$)/g)) {
                const size = Number(match[2]);
                if (!(size > 0) || (best && (largest === false ? size >= best.size : size <= best.size))) continue;
                const url = accept(match[1]);
                if (url) best = {url, size};
            }
            if (best) return best;
            if (!/[\s,]/.test(entries)) {
                const url = accept(entries);
                if (url) return {url, size: 1};
            }
        }
        return null;
    }

    if (picture) {
        for (const child of picture.children) {
            if (child === img) break;
            if (child.tagName !== 'SOURCE') continue;
            const type = child.getAttribute('type')?.trim();
            if (type && !/^image\/(?:webp|png|jpe?g|gif|avif)$/i.test(type)) continue;
            const media = child.getAttribute('media')?.trim();
            if (media && !/^(?:screen|all)$/i.test(media) && !window.matchMedia?.(media).matches) continue;
            const selected = choose(child);
            if (selected) return selected;
        }
    }
    return choose(img);
}
