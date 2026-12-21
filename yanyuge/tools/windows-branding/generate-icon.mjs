import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { Resvg } from '@resvg/resvg-js';
import { Data } from 'resedit';

const [source, target, iconDir] = process.argv.slice(2);
mkdirSync(iconDir, { recursive: true });
const svg = readFileSync(source);
const ico = new Data.IconFile();
for (const size of [16, 20, 24, 32, 40, 48, 64, 96, 128, 256]) {
    const image = new Resvg(svg, {
        fitTo: { mode: 'width', value: size },
        font: { loadSystemFonts: false },
    }).render();
    if (image.width !== size || image.height !== size) {
        throw new Error('Launcher artwork must be square');
    }
    const png = image.asPng();
    writeFileSync(join(iconDir, `${size}.png`), png);
    ico.icons.push({ data: new Data.RawIconItem(png, size, size, 32), planes: 1 });
}
mkdirSync(dirname(target), { recursive: true });
writeFileSync(target, Buffer.from(ico.generate()));
