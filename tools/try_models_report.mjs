// Writes <folder>/report.md from the answers tools/try_models.sh collected: speeds first, then every answer side by side.
import fs from 'node:fs';
const dir = process.argv[2];
const middle = (list, at = 0.5) => list.length ? [...list].sort((a, b) => a - b)[Math.floor((list.length - 1) * at)] : null;
const s = ms => ms == null ? '-' : (ms / 1000).toFixed(2) + ' s';
const models = fs.readdirSync(dir).filter(f => f.endsWith('.jsonl')).map(f => {
  const rows = fs.readFileSync(`${dir}/${f}`, 'utf8').split('\n').filter(l => l.startsWith('{')).map(l => JSON.parse(l));
  return { name: f.slice(0, -6), rows, said: rows.flatMap(r => r.talk).filter(t => !t.fixed) };
}).filter(m => m.rows.length);
const out = ['# Models tried as Mochi', '', 'Untuned, the app\'s own prompt, 32 short talks from both partners. One run each.', '',
  '| Model | Runs on | Loads in | First words, middle / slowest tenth | Whole answer, middle | App memory at most | No answer |', '|---|---|---:|---:|---:|---:|---:|'];
for (const m of models) {
  const got = m.said.filter(t => t.mochi), first = got.map(t => t.firstMs);
  out.push(`| ${m.name} | ${[...new Set(m.rows.map(r => r.backend ?? 'GPU'))].join(', ')} | ${s(middle(m.rows.map(r => r.loadMs).filter(Boolean)))} | ${s(middle(first))} / ${s(middle(first, 0.9))} | ${s(middle(got.map(t => t.ms)))} | ${Math.max(...m.rows.map(r => r.mb ?? 0)) || '-'} MB | ${m.said.length - got.length} of ${m.said.length} |`);
}
for (const id of models[0]?.rows.map(r => r.id) ?? []) {
  const all = models.map(m => [m.name, m.rows.find(r => r.id === id)]).filter(([, r]) => r);
  all[0][1].talk.forEach((t, i) => out.push('', `**${id} ${all[0][1].you}: ${t.said}**`, '', ...all.map(([name, r]) => `- ${name}: ${r.talk[i]?.mochi ?? '(no answer)'}`)));
}
fs.writeFileSync(`${dir}/report.md`, out.join('\n') + '\n');
console.log(out.slice(4, 6 + models.length).join('\n'));
