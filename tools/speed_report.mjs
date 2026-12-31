// One row per answer for each model: node tools/speed_report.mjs build/try_models  (reads speed_<model>.jsonl, writes speed.md)
import fs from 'fs';
const dir = process.argv[2] ?? 'build/try_models';
const order = ['LFM2.5-VL-450M', 'Qwen3.5-0.8B-small', 'Qwen3.5-0.8B', 'Qwen3.5-0.8B-VL', 'LFM2.5-VL-1.6B', 'LFM3-1.7B', 'LFM3-Omni-2B'];
const models = order.filter(m => fs.existsSync(`${dir}/speed_${m}.jsonl`)).map(name => ({
  name, rows: fs.readFileSync(`${dir}/speed_${name}.jsonl`, 'utf8').trim().split('\n').map(JSON.parse)
    .flatMap(c => c.talk.map((t, i) => ({ ...t, id: `${c.id} ${i + 1}`, you: c.you, load: c.loadMs, mb: c.mb }))),
}));
const mid = a => { a = a.filter(Number.isFinite).sort((x, y) => x - y); return a.length ? a[a.length >> 1] : NaN; };
const high = a => { a = a.filter(Number.isFinite).sort((x, y) => x - y); return a.length ? a[Math.ceil(a.length * 0.9) - 1] : NaN; };
const s = ms => (ms / 1000).toFixed(2), n = x => Number.isFinite(x) ? Math.round(x).toLocaleString('en') : '-';
const cell = x => String(x ?? '(nothing)').replace(/\|/g, '/').replace(/\s+/g, ' ');
const lines = ['# Speed of each answer', '',
  'Tokens in: the whole prompt (rules, examples, chat, question). First words and total are what the person waits for; the speeds are LiteRT-LM\'s own count.', '',
  '| Model | First words, median (slowest tenth from) | Prompt speed | Writing speed | Total, median (slowest tenth from) | Tokens in | Tokens out | Memory |', '|---|---:|---:|---:|---:|---:|---:|---:|'];
for (const m of models) {
  const r = m.rows.filter(t => !t.fixed), of = k => r.map(t => t[k]);
  lines.push(`| ${m.name} | ${s(mid(of('firstMs')))} s (${s(high(of('firstMs')))} s) | ${n(mid(of('readPerS')))} tokens/s | ${n(mid(of('writtenPerS')))} tokens/s | ${s(mid(of('ms')))} s (${s(high(of('ms')))} s) | ${n(mid(of('read')))} | ${n(mid(of('written')))} | ${n(Math.max(...m.rows.map(t => t.mb)))} MB |`);
}
const summary = lines.slice();
for (const [i, t] of models[0].rows.entries()) {
  lines.push('', `**${t.id}, ${t.you}: ${cell(t.said)}**`, '');
  if (t.fixed) { lines.push(`Built-in answer, no model: ${cell(t.mochi)}`); continue; }
  lines.push('| Model | First words | Prompt speed | Writing speed | Total | Tokens in | Tokens out | Answer |', '|---|---:|---:|---:|---:|---:|---:|---|');
  for (const m of models) { const a = m.rows[i]; if (a) lines.push(`| ${m.name} | ${s(a.firstMs)} s | ${n(a.readPerS)}/s | ${n(a.writtenPerS)}/s | ${s(a.ms)} s | ${n(a.read)} | ${n(a.written)} | ${cell(a.mochi)} |`); }
}
fs.writeFileSync(`${dir}/speed.md`, lines.join('\n') + '\n');
console.log(summary.slice(4).join('\n'));
