const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const script = fs.readFileSync(path.join(__dirname, '../../main/resources/static/app.js'), 'utf8');
const handler = script.slice(script.indexOf("bindForm('extract-form', async () => {"), script.indexOf("bindForm('crawl-form'"));

function createUi({api, reload = async () => {}}) {
  const elements = new Map();
  const notices = [];
  const tabs = [];
  const timers = new Set();
  let submit;
  function getElement(id) {
    if (!elements.has(id)) elements.set(id, {
      value: id === 'source-text' ? 'Original source passage' : '',
      textContent: '', hidden: true, attributes: {}, scrolls: [],
      setAttribute(name, value) { this.attributes[name] = value; },
      scrollIntoView(options) { this.scrolls.push(options); }
    });
    return elements.get(id);
  }
  vm.runInNewContext(handler, {
    $: getElement, api, reload, Date,
    notice: (...args) => notices.push(args),
    switchTab: id => tabs.push(id),
    bindForm: (id, action) => { submit = action; },
    setInterval: callback => { timers.add(callback); return callback; },
    clearInterval: callback => timers.delete(callback)
  });
  return {submit, getElement, notices, tabs, timers};
}

test('shows progress next to the button while the request is pending', async () => {
  let finish;
  const ui = createUi({api: () => new Promise(resolve => { finish = resolve; })});
  const pending = ui.submit();
  assert.equal(ui.getElement('extract-status').hidden, false);
  assert.match(ui.getElement('extract-status').textContent, /Waiting for Ollama/);
  assert.equal(ui.getElement('extract-button').textContent, 'Extracting…');
  assert.equal(ui.getElement('extract-form').attributes['aria-busy'], 'true');
  assert.equal(ui.timers.size, 1);
  finish([]);
  await pending;
  assert.equal(ui.timers.size, 0);
  assert.equal(ui.getElement('extract-form').attributes['aria-busy'], 'false');
});

test('empty results stay beside the unchanged source without opening an empty review', async () => {
  const ui = createUi({api: async () => []});
  await ui.submit();
  assert.match(ui.getElement('extract-status').textContent, /No suggestions were saved/);
  assert.equal(ui.getElement('source-text').value, 'Original source passage');
  assert.equal(ui.tabs.length, 0);
  assert.equal(ui.getElement('extract-button').textContent, 'Extract suggestions');
});

test('successful extraction opens and scrolls to the review screen', async () => {
  let refreshed = false;
  const ui = createUi({api: async () => [{id: 'suggestion'}], reload: async () => { refreshed = true; }});
  await ui.submit();
  assert.equal(refreshed, true);
  assert.deepEqual(ui.tabs, ['review']);
  assert.equal(ui.getElement('review').scrolls.length, 1);
  assert.match(ui.notices[0][0], /1 suggestions saved/);
  assert.equal(ui.timers.size, 0);
});

test('request errors remain visible beside the button and keep the source', async () => {
  const ui = createUi({api: async () => { throw new Error('Model unavailable'); }});
  await assert.rejects(ui.submit(), /Model unavailable/);
  assert.match(ui.getElement('extract-status').textContent, /Extraction failed: Model unavailable/);
  assert.equal(ui.getElement('source-text').value, 'Original source passage');
  assert.equal(ui.getElement('extract-button').textContent, 'Extract suggestions');
  assert.equal(ui.timers.size, 0);
});

test('refresh failure explains that suggestions were already saved', async () => {
  const ui = createUi({api: async () => [{id: 'saved'}], reload: async () => { throw new Error('Session unavailable'); }});
  await assert.rejects(ui.submit(), /Session unavailable/);
  assert.match(ui.getElement('extract-status').textContent, /1 suggestions were saved, but the view could not refresh/);
  assert.equal(ui.tabs.length, 0);
  assert.equal(ui.timers.size, 0);
});
