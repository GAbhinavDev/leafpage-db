'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
class Element {
  constructor(tag = 'div') { this.tag = tag; this.children = []; this.value = ''; this.textContent = ''; this.listeners = {}; }
  append(...nodes) {
    this.children.push(...nodes);
    if (this.tag === 'select' && this.children.length === 1) this.value = String(nodes[0].value);
  }
  replaceChildren(...nodes) { this.children = nodes; }
  addEventListener(event, fn) { this.listeners[event] = fn; }
  change(value) { this.value = value; this.listeners.change(); }
}
const ids = Object.fromEntries(['height', 'root', 'range', 'cache', 'path', 'predicate', 'metrics', 'sequence', 'pages'].map(id => [id, new Element(['range', 'cache', 'path'].includes(id) ? 'select' : 'div')]));
ids.cache.value = 'cold'; ids.path.value = 'index';
const document = { getElementById: id => ids[id], createElement: tag => new Element(tag) };
const context = vm.createContext({ window: {}, document });
vm.runInContext(fs.readFileSync('docs/run.js', 'utf8'), context);
vm.runInContext(fs.readFileSync('docs/app.js', 'utf8'), context);
const data = context.window.LEAF_RUN;
assert.equal(ids.range.children.length, data.cases.length);
for (let i = 0; i < data.cases.length; i++) {
  ids.range.change(String(i));
  for (const cache of ['cold', 'warm']) {
    ids.cache.change(cache);
    for (const path of ['index', 'scan']) {
      ids.path.change(path);
      const item = data.cases[i], visits = item[path][cache].visits;
      assert.equal(ids.metrics.children[0].children[1].textContent, item.scan[cache].rows);
      assert.equal(ids.metrics.children[0].children[2].textContent, item.index[cache].rows);
      assert.equal(ids.metrics.children[1].children[1].textContent, item.scan[cache].visits.length);
      assert.equal(ids.metrics.children[1].children[2].textContent, item.index[cache].visits.length);
      assert.equal(ids.sequence.textContent, 'Visit order: ' + visits.map(id => '#' + id).join(' → '));
      assert.equal(ids.pages.children.length, data.pages.length);
      ids.pages.children.forEach((card, n) => assert.equal(card.className.includes('visited'), visits.includes(data.pages[n].id)));
    }
  }
}
console.log('PASS rendered range, buffer and path controls against exported observations');
