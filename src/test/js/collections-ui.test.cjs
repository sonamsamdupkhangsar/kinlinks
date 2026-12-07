const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const source = fs.readFileSync(path.join(__dirname, '../../main/resources/static/app.js'), 'utf8');
const pickerCode = source.slice(source.indexOf('function fillEntitySelect('), source.indexOf("$('add-link').onclick"));
const collectionCode = source.slice(source.indexOf('function entitiesForCollection('), source.indexOf('function renderCollections('));

class Option {
  constructor(text, value) { this.text = text; this.value = value; this.selected = false; }
}
class Node {
  constructor(tag) { this.tag = tag; this.children = []; this.options = []; this.currentValue = ''; }
  append(...children) { this.children.push(...children); }
  add(option) {
    this.options.push(option);
    if (option.selected) this.value = option.value;
  }
  replaceChildren(...children) {
    this.children = children;
    this.options = this.tag === 'select' ? [...children] : [];
    this.currentValue = this.options[0]?.value || '';
  }
  get value() { return this.currentValue; }
  set value(value) { this.currentValue = this.options.some(option => option.value === value) ? value : ''; }
}
function setup() {
  const state = {entities: [
    {id: 'person', name: 'Recruiter', type: 'PERSON'},
    {id: 'company', name: 'Employer', type: 'ORGANIZATION'},
    {id: 'place', name: 'Office', type: 'PLACE'}
  ]};
  const collections = [
    {id: 'recruiters', name: 'Recruiters', entity_ids: ['person']},
    {id: 'contacted', name: 'Contacted', entity_ids: ['person', 'company']},
    {id: 'empty', name: 'Empty', entity_ids: []}
  ];
  const context = vm.createContext({state, collections, Option, element: tag => new Node(tag)});
  vm.runInContext(pickerCode + '\n' + collectionCode, context);
  return context;
}

test('collections include any entity type and an entity may match multiple collections', () => {
  const ui = setup();
  assert.deepEqual(Array.from(ui.entitiesForCollection('recruiters'), entity => entity.id), ['person']);
  assert.deepEqual(Array.from(ui.entitiesForCollection('contacted'), entity => entity.id), ['person', 'company']);
  assert.deepEqual(Array.from(ui.entitiesForCollection(''), entity => entity.id), ['person', 'company', 'place']);
});

test('empty and missing collections never fall back to all entities', () => {
  const ui = setup();
  assert.equal(ui.entitiesForCollection('empty').length, 0);
  assert.equal(ui.entitiesForCollection('deleted').length, 0);
});

test('filtering an identity list clears excluded selections instead of selecting another entity', () => {
  const ui = setup(); const select = new Node('select');
  ui.fillEntitySelect(select); select.value = 'company';
  ui.fillEntitySelect(select, 'Select subject', 'contacted');
  assert.equal(select.value, 'company');
  ui.fillEntitySelect(select, 'Select subject', 'recruiters');
  assert.equal(select.value, '');
  assert.deepEqual(select.options.map(option => option.value), ['', 'person']);
});

test('review pickers have independent filters and retain explicit new-entity choices', () => {
  const ui = setup();
  const subject = ui.createIdentityPicker('Subject identity', 'Recruiter');
  const object = ui.createIdentityPicker('Object identity', 'Employer');
  const subjectFilter = subject.wrapper.children[0].children[0];
  subjectFilter.value = 'recruiters'; subjectFilter.onchange();
  assert.equal(subject.select.options.some(option => option.value === 'company'), false);
  assert.equal(object.select.options.some(option => option.value === 'company'), true);
  assert.equal(subject.select.options.some(option => option.value === 'NEW:PERSON'), true);
  subject.select.value = 'NEW:PERSON';
  subjectFilter.value = 'empty'; subjectFilter.onchange();
  assert.equal(subject.select.value, 'NEW:PERSON');
});

test('collection selectors preserve existing filters and clear deleted filters', () => {
  const ui = setup(); const select = new Node('select');
  ui.fillCollectionSelect(select); select.value = 'recruiters';
  ui.fillCollectionSelect(select); assert.equal(select.value, 'recruiters');
  ui.collections.splice(0, 1);
  ui.fillCollectionSelect(select); assert.equal(select.value, '');
});
