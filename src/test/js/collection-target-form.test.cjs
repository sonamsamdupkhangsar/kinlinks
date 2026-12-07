const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const script = fs.readFileSync(path.join(__dirname, '../../main/resources/static/app.js'), 'utf8');
const controls = script.slice(script.indexOf('function updateConnectionTarget()'), script.indexOf('function renderCollections()'));
const submission = script.slice(script.indexOf("bindForm('link-form'"), script.indexOf("bindForm('field-form'"));

function setup() {
  const elements = new Map(); const calls = []; let submit;
  const collections = [{id: 'parents', name: 'Parents', entity_ids: ['father', 'mother']}];
  function element(id) {
    if (!elements.has(id)) elements.set(id, {value: '', options: [], textContent: '',
      add(option) { this.options.push(option); },
      replaceChildren(...options) { this.options = options; this.value = options[0]?.value || ''; },
      close() {}, reset() {}
    });
    return elements.get(id);
  }
  const context = vm.createContext({
    $: element, collections,
    Option: function(text, value) { this.text = text; this.value = value; },
    nameOf: id => ({father: 'Father', mother: 'Mother'})[id],
    fillEntitySelect: select => select.replaceChildren({text: 'Entity', value: 'father'}),
    api: async (url, body) => { calls.push({url, body}); return {}; },
    reload: async () => {}, notice: () => {}, bindForm: (id, action) => { submit = action; }
  });
  vm.runInContext(controls + '\n' + submission, context);
  const ui = {element, calls, submit, controls: context};
  return ui;
}

test('collection choice displays its members and hides the entity filter', () => {
  const ui = setup(); ui.element('link-target-type').value = 'COLLECTION';
  ui.controls.updateConnectionTarget();
  assert.equal(ui.element('link-to-collection').hidden, true);
  assert.equal(ui.element('link-to').options[1].text, 'Parents · 2 members');
  ui.element('link-to').value = 'parents'; ui.controls.previewCollectionTarget();
  assert.match(ui.element('link-target-preview').textContent, /Father, Mother/);
  assert.match(ui.element('link-target-preview').textContent, /follows membership changes/);
});

test('saving a collection target sends no entity target', async () => {
  const ui = setup(); ui.element('link-target-type').value = 'COLLECTION';
  ui.element('link-from').value = 'me'; ui.element('link-to').value = 'parents';
  ui.element('link-relation').value = 'CHILD_OF';
  await ui.submit();
  assert.equal(ui.calls[0].body.fromId, 'me');
  assert.equal(ui.calls[0].body.toId, '');
  assert.equal(ui.calls[0].body.toCollectionId, 'parents');
});

test('saving an individual target sends no collection target', async () => {
  const ui = setup(); ui.element('link-target-type').value = 'ENTITY';
  ui.element('link-from').value = 'me'; ui.element('link-to').value = 'father';
  await ui.submit();
  assert.equal(ui.calls[0].body.toId, 'father');
  assert.equal(ui.calls[0].body.toCollectionId, '');
});
