'use strict';
const data = window.LEAF_RUN;
const byId = id => document.getElementById(id);
const range = byId('range'), cache = byId('cache'), path = byId('path');
byId('height').textContent = data.height;
byId('root').textContent = '#' + data.root;
data.cases.forEach((item, i) => {
  const option = document.createElement('option');
  option.value = i;
  option.textContent = item.label + ' (' + item.low + '–' + item.high + ')';
  range.append(option);
});
function row(label, a, b) {
  const tr = document.createElement('tr');
  const th = document.createElement('th'); th.scope = 'row'; th.textContent = label; tr.append(th);
  for (const value of [a, b]) { const td = document.createElement('td'); td.textContent = value; tr.append(td); }
  return tr;
}
function render() {
  const item = data.cases[Number(range.value)];
  const scan = item.scan[cache.value], index = item.index[cache.value];
  byId('predicate').textContent = 'Keys ' + item.low + ' through ' + item.high + ' inclusive · ' + scan.rows + ' matching rows in both paths';
  const unique = r => new Set(r.visits).size;
  const ms = r => (r.nanos / 1000000).toFixed(3) + ' ms';
  byId('metrics').replaceChildren(
    row('Rows returned', scan.rows, index.rows),
    row('Logical page visits', scan.visits.length, index.visits.length),
    row('Unique pages visited', unique(scan), unique(index)),
    row('Buffer hits', scan.hits, index.hits),
    row('File-read calls', scan.reads, index.reads),
    row('Elapsed (single run)', ms(scan), ms(index))
  );
  const visits = item[path.value][cache.value].visits;
  byId('sequence').textContent = 'Visit order: ' + visits.map(id => '#' + id).join(' → ');
  const cards = data.pages.map(p => {
    const card = document.createElement('div');
    const positions = visits.flatMap((id, i) => id === p.id ? [i + 1] : []);
    card.className = 'page' + (positions.length ? ' visited' : '');
    const title = document.createElement('strong'); title.textContent = '#' + p.id + ' · ' + p.kind; card.append(title);
    const detail = document.createElement('span');
    detail.textContent = p.kind === 'leaf' ? p.count + ' rows · keys ' + p.first + '–' + p.last + ' · next ' + p.next : 'Separators ' + p.keys.join(', ') + ' · children ' + p.children.join(', ');
    card.append(detail);
    const order = document.createElement('span'); order.textContent = positions.length ? 'Visits ' + positions.join(', ') : 'Not visited'; card.append(order);
    return card;
  });
  byId('pages').replaceChildren(...cards);
}
for (const control of [range, cache, path]) control.addEventListener('change', render);
render();
for (const observation of window.RECOVERY_RUN) {
  const card = document.createElement('article'); card.className = 'recovery-card';
  const title = document.createElement('h3'); title.textContent = 'Halt: ' + observation.hook; card.append(title);
  const before = document.createElement('p');
  before.textContent = 'At halt — WAL ' + observation.walAtHalt + ' bytes (was ' + observation.walBefore + '); raw page #0 = ' + observation.raw0 + ', #1 = ' + observation.raw1 + '.';
  card.append(before);
  const after = document.createElement('p');
  after.textContent = 'After reopen — WAL ' + observation.walAfter + ' bytes; root #' + observation.root + ', page #0 = ' + observation.page0 + ', #1 = ' + observation.page1 + '.';
  card.append(after);
  const status = document.createElement('p'); status.setAttribute('aria-live', 'polite');
  const controls = document.createElement('div');
  const previous = document.createElement('button'); previous.type = 'button'; previous.textContent = 'Previous';
  const next = document.createElement('button'); next.type = 'button'; next.textContent = 'Next';
  let step = 0;
  function showStep() {
    status.textContent = 'Recovery action ' + (step + 1) + ' / ' + observation.events.length + ': ' + observation.events[step];
    previous.disabled = step === 0; next.disabled = step === observation.events.length - 1;
  }
  previous.addEventListener('click', () => { if (step > 0) { step--; showStep(); } });
  next.addEventListener('click', () => { if (step < observation.events.length - 1) { step++; showStep(); } });
  controls.append(previous, next); card.append(controls, status); showStep();
  byId('recovery').append(card);
}
