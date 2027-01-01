import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { Data } from 'resedit';

const [target, iconDir, ...sizes] = process.argv.slice(2);
const ico = new Data.IconFile();
for (const size of sizes.map(Number)) {
    const png = readFileSync(join(iconDir, `${size}.png`));
    ico.icons.push({ data: new Data.RawIconItem(png, size, size, 32), planes: 1 });
}
writeFileSync(target, Buffer.from(ico.generate()));
