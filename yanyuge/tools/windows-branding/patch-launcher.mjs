import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { NtExecutable, NtExecutableResource } from 'pe-library';
import { Data, Resource } from 'resedit';

const [source, icon, target] = process.argv.slice(2);
assert.notEqual(resolve(source), resolve(target), 'Never overwrite the original launcher');
const exe = NtExecutable.from(readFileSync(source));
const resources = NtExecutableResource.from(exe);
const groups = Resource.IconGroupEntry.fromEntries(resources.entries);
// Multiple groups may represent unrelated UI resources. Require review if upstream changes this.
assert.equal(groups.length, 1, 'Expected one application icon group');
const [{ id, lang }] = groups;
const icons = Data.IconFile.from(readFileSync(icon)).icons.map(item => item.data);
assert.ok(icons.length > 0, 'Empty launcher icon');

// Preserve all non-icon resources, including version info and manifest, byte for byte.
function otherResources(entries) {
    return new Map(entries.filter(entry => entry.type !== 3 && entry.type !== 14)
        .map(({ type, id, lang, codepage, bin }) => [JSON.stringify([type, id, lang, codepage]), Buffer.from(bin)]));
}

const original = otherResources(resources.entries);
Resource.IconGroupEntry.replaceIconsForResource(resources.entries, id, lang, icons);
resources.outputResource(exe);
const output = Buffer.from(exe.generate());
const { entries } = NtExecutableResource.from(NtExecutable.from(output));
assert.deepEqual(otherResources(entries), original, 'Unexpected non-icon resource changes');
const [group] = Resource.IconGroupEntry.fromEntries(entries);
assert.equal(group.id, id);
assert.equal(group.lang, lang);
assert.equal(group.icons.length, icons.length);
for (const [index, item] of group.icons.entries()) {
    const data = entries.find(entry => entry.type === 3 && entry.lang === lang && entry.id === item.iconID);
    const expected = icons[index];
    assert.equal(item.width || 256, expected.width || 256);
    assert.equal(item.height || 256, expected.height || 256);
    assert.ok(data && Buffer.from(data.bin).equals(Buffer.from(expected.bin)), 'Incorrect icon payload');
}
writeFileSync(target, output);
