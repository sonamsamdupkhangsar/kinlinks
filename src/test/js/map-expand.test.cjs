const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const source = fs.readFileSync(path.join(__dirname, '../../main/resources/static/app.js'), 'utf8');
const handlers = source.slice(source.indexOf('const mapWorkspace ='), source.indexOf('new ResizeObserver('));

function setup() {
  const workspace = {parentNode: null, nextSibling: null, selectedEntity: 'kept-selection'};
  const sibling = {};
  const home = {children: [workspace, sibling], insertBefore(node, next) {
    remove(node); this.children.splice(this.children.indexOf(next), 0, node); node.parentNode = this;
  }};
  workspace.parentNode = home; workspace.nextSibling = sibling;
  const button = {attributes: {}, setAttribute(key, value) { this.attributes[key] = value; }, focus() { this.focused = true; }};
  const dialog = {open: false, children: [],
    append(node) { remove(node); this.children.push(node); node.parentNode = this; },
    showModal() { this.open = true; },
    close() { this.open = false; this.onClose(); },
    addEventListener(event, action) { if (event === 'close') this.onClose = action; }
  };
  function remove(node) {
    const children = node.parentNode.children;
    children.splice(children.indexOf(node), 1);
  }
  let redraws = 0;
  const elements = {'graph': {closest: () => workspace}, 'expand-map': button, 'map-dialog': dialog};
  vm.runInNewContext(handlers, {$: id => elements[id], renderGraph: () => redraws++});
  return {workspace, sibling, home, button, dialog, redraws: () => redraws};
}

test('expanding moves the same workspace into a modal and redraws at its new size', () => {
  const ui = setup(); ui.button.onclick();
  assert.equal(ui.dialog.open, true);
  assert.equal(ui.dialog.children[0], ui.workspace);
  assert.equal(ui.home.children.includes(ui.workspace), false);
  assert.equal(ui.button.textContent, 'Restore map');
  assert.equal(ui.button.attributes['aria-expanded'], 'true');
  assert.equal(ui.workspace.selectedEntity, 'kept-selection');
  assert.equal(ui.redraws(), 1);
});

test('restoring returns the map to its original place and returns focus', () => {
  const ui = setup(); ui.button.onclick(); ui.button.onclick();
  assert.equal(ui.dialog.open, false);
  assert.deepEqual(ui.home.children, [ui.workspace, ui.sibling]);
  assert.equal(ui.button.textContent, 'Expand map');
  assert.equal(ui.button.attributes['aria-expanded'], 'false');
  assert.equal(ui.button.focused, true);
  assert.equal(ui.redraws(), 2);
});

test('closing the native dialog also restores the map and permits reopening', () => {
  const ui = setup(); ui.button.onclick(); ui.dialog.close();
  assert.equal(ui.workspace.parentNode, ui.home);
  ui.button.onclick();
  assert.equal(ui.workspace.parentNode, ui.dialog);
  assert.equal(ui.dialog.open, true);
});
