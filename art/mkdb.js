// Builds assets/devices.tsv.gz ("CODE\tName") from Google Play's supported_devices.csv and
// the MobileModels markdown lists. Usage: node mkdb.js <dl dir> <out file>
const fs = require('fs'), path = require('path'), zlib = require('zlib');
const [dl, outFile] = process.argv.slice(2);
const map = new Map();
const stats = {};
function put(code, name, src) {
  code = code.trim().toUpperCase(); name = name.replace(/\s+/g, ' ').trim();
  if (!code || !name || code.length < 2 || name.toUpperCase() === code) return;
  if (map.has(code)) return; // earlier sources win
  map.set(code, name); stats[src] = (stats[src] || 0) + 1;
}

// 1) Google Play (UTF-16LE CSV with quoted fields)
const csv = fs.readFileSync(path.join(dl, 'supported_devices.csv')).toString('utf16le').replace(/^﻿/, '');
for (const line of csv.split(/\r?\n/).slice(1)) {
  const f = []; let cur = '', q = false;
  for (let i = 0; i < line.length; i++) {
    const c = line[i];
    if (q) { if (c === '"' && line[i + 1] === '"') { cur += '"'; i++ } else if (c === '"') q = false; else cur += c }
    else if (c === '"') q = true; else if (c === ',') { f.push(cur); cur = '' } else cur += c;
  }
  f.push(cur);
  const [brand, market, , model] = f;
  if (!market || !model) continue;
  const b = (brand || '').trim();
  const name = b && !market.toLowerCase().includes(b.toLowerCase().split(' ')[0]) ? b + ' ' + market : market;
  put(model, name, 'google');
}

// 2) MobileModels: English lists first, then the Chinese ones (CJK variant words trimmed off)
const root = fs.readdirSync(dl).filter(d => d.startsWith('mm'))
  .map(d => path.join(dl, d)).find(d => fs.statSync(d).isDirectory());
const brands = path.join(root, fs.readdirSync(root)[0], 'brands');
const files = fs.readdirSync(brands).filter(f => f.endsWith('.md') && !f.startsWith('apple'));
const order = files.filter(f => f.includes('_en')).concat(files.filter(f => !f.includes('_en')));
const cjk = /[　-鿿＀-￯]/;
for (const f of order) {
  for (const line of fs.readFileSync(path.join(brands, f), 'utf8').split('\n')) {
    const m = line.match(/^((?:`[^`]+`\s*)+):\s*(.+)$/);
    if (!m) continue;
    let words = m[2].replace(/\*\*/g, '').trim().split(' ');
    while (words.length > 1 && cjk.test(words[words.length - 1])) words.pop();
    if (cjk.test(words.join(' '))) words = words.filter(w => !cjk.test(w));
    const name = words.join(' ').replace(/[（(][^）)]*[）)]$/, '').trim();
    for (const c of m[1].match(/`([^`]+)`/g)) put(c.slice(1, -1), name, 'mobilemodels');
  }
}

const tsv = [...map].map(([k, v]) => k + '\t' + v).join('\n') + '\n';
fs.writeFileSync(outFile, tsv); // plain: the build would unpack a .gz anyway
console.log(map.size, 'codes', stats, 'gz bytes', fs.statSync(outFile).size);
for (const c of ['V2547A', 'SM-S931B', 'SM-S938U', 'PIXEL 9 PRO', '2312DRA50G', 'CPH2581', 'V2309A', '23127PN0CC', 'PJZ110', 'ALN-AL00'])
  console.log(c, '→', map.get(c));
