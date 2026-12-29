// Responsive image candidates can be larger than the preview WebKit selects
// for a small card. Keep the site's source order and validate every address.
const imageSets = ['data-srcset', 'data-lazy-srcset', 'data-original-srcset', 'srcset'];
const imageDescriptor = /^(?:\d+w|(?:\d*\.)?\d+(?:[Ee][+-]?\d+)?x)$/;
function responsiveImage(img, accept, largest) {
    'use strict';
    const picture = img.parentElement?.tagName === 'PICTURE' && img.parentElement;
    if (!picture && !imageSets.some(key => img.hasAttribute(key))) return null;

    function choose(element) {
        for (const key of imageSets) {
            const entries = element.getAttribute(key)?.trim();
            if (!entries) continue;
            let best = null;
            // Read a URL up to whitespace, including crop parameters and data
            // URLs. Only a trailing comma separates a descriptor-free 1x URL.
            const tokens = /[^\s,]\S*/g;
            let token;
            while ((token = tokens.exec(entries))) {
                let address = token[0], size = 1;
                if (address.endsWith(',')) {
                    let end = address.length;
                    while (address[end - 1] === ',') end--;
                    address = address.slice(0, end);
                } else {
                    const comma = entries.indexOf(',', tokens.lastIndex);
                    const end = comma < 0 ? entries.length : comma;
                    const descriptor = entries.slice(tokens.lastIndex, end).trim();
                    tokens.lastIndex = end + 1;
                    if (descriptor) {
                        if (!imageDescriptor.test(descriptor)) continue;
                        size = Number(descriptor.slice(0, -1));
                        if (!Number.isFinite(size) || size <= 0) continue;
                    }
                }
                if (best && (largest === false ? size >= best.size : size <= best.size)) continue;
                const url = accept(address);
                if (url) best = {url, size};
            }
            if (best) return best;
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
