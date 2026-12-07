const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const script = fs.readFileSync(path.join(__dirname, '../../main/resources/static/app.js'), 'utf8');
const graphCode = script.slice(script.indexOf('function renderGraph()'), script.indexOf("const mapWorkspace ="));
const filterCode = script.slice(script.indexOf('function entitiesForCollection('), script.indexOf('function fillCollectionSelect('));
const changeCode = script.slice(script.indexOf('async function applyExploreCollection()'), script.indexOf("$('link-from-collection').onchange"));

class Node {
  constructor(tag) { this.tag = tag; this.children = []; this.attributes = {}; this.clientWidth = 600; this.scrollTop = 0; }
  replaceChildren(...children) { this.children = children; }
  append(...children) { this.children.push(...children); }
  setAttribute(name, value) { this.attributes[name] = value; }
}
function setup(count = 4) {
  const entities = Array.from({length: count}, (_, i) => ({id: 'entity-' + i, name: 'Entity ' + i, type: 'PERSON'}));
  const state = {entities, links: [
    {from_id: 'entity-0', to_id: 'entity-1', relation: 'KNOWS'},
    {from_id: 'entity-1', to_id: 'entity-2', relation: 'KNOWS'},
    {from_id: 'entity-0', to_id: 'outside', relation: 'KNOWS'}
  ]};
  const elements = new Map();
  function getElement(id) {
    if (!elements.has(id)) elements.set(id, new Node('div'));
    return elements.get(id);
  }
  getElement('explore-collection').value = 'collection';
  const collections = [
    {id: 'collection', name: 'Research', entity_ids: entities.map(entity => entity.id)},
    {id: 'second', name: 'Other research', entity_ids: ['entity-3']},
    {id: 'empty', name: 'Empty', entity_ids: []}
  ];
  let detailCalls = 0;
  const context = vm.createContext({state, collections, selectedId: 'entity-0',
    $: getElement,
    document: {createElementNS: (namespace, tag) => new Node(tag)},
    element: (tag, text) => Object.assign(new Node(tag), {textContent: text}),
    renderEntities: () => {}, renderDetail: async () => { detailCalls++; },
    notice: () => {}, showEvidence: () => {}, nameOf: id => id
  });
  vm.runInContext(filterCode + '\n' + graphCode + '\n' + changeCode, context);
  return {context, getElement, detailCalls: () => detailCalls};
}
function svgNodes(ui) { return ui.getElement('graph').children[0].children.filter(node => node.tag === 'g'); }

test('selected entities do not hide disconnected collection members or other members links', () => {
  const ui = setup(); ui.context.renderGraph();
  assert.equal(svgNodes(ui).length, 4);
  assert.equal(ui.getElement('graph').children[0].children.filter(node => node.tag === 'line').length, 2);
  assert.equal(ui.getElement('selected-title').textContent, 'Research · 4 entities');
});

test('clicking a node highlights it and opens details while retaining all map members', () => {
  const ui = setup(); ui.context.renderGraph();
  svgNodes(ui)[2].onclick();
  assert.equal(ui.context.selectedId, 'entity-2');
  assert.equal(svgNodes(ui).length, 4);
  assert.equal(ui.detailCalls(), 1);
  assert.equal(svgNodes(ui)[2].children.find(node => node.tag === 'rect').attributes.class, 'selected');
});

test('changing the collection redraws immediately and clears a selection outside it', async () => {
  const ui = setup(); ui.context.renderGraph();
  ui.getElement('graph').scrollTop = 100;
  ui.getElement('explore-collection').value = 'second';
  await ui.getElement('explore-collection').onchange();
  assert.equal(svgNodes(ui).length, 1);
  assert.equal(ui.context.selectedId, null);
  assert.equal(ui.getElement('graph').scrollTop, 0);
  assert.equal(ui.getElement('selected-title').textContent, 'Other research · 1 entities');
  ui.getElement('explore-collection').value = 'empty';
  await ui.getElement('explore-collection').onchange();
  assert.match(ui.getElement('graph').children[0].textContent, /No entities in this view/);
});

test('large collections render every member instead of stopping at twenty', () => {
  const ui = setup(35); ui.context.renderGraph();
  assert.equal(svgNodes(ui).length, 35);
  const viewBox = ui.getElement('graph').children[0].attributes.viewBox.split(' ').map(Number);
  assert.ok(viewBox[2] > ui.getElement('graph').clientWidth);
  assert.match(ui.getElement('connections').children[0].textContent, /All 35 entities/);
});


test('map cards show collection names with consistent colors and complete membership tooltips', () => {
  const ui = setup();
  ui.context.collections.push({id: 'third', name: 'Recruiters', entity_ids: ['entity-0']});
  ui.context.collections.push({id: 'fourth', name: 'People contacted', entity_ids: ['entity-0']});
  ui.context.renderGraph();
  const first = svgNodes(ui)[0];
  const labels = first.children.filter(node => node.attributes.class === 'collection-label');
  assert.equal(labels.length, 2);
  assert.equal(labels[0].textContent, 'Research');
  assert.match(labels[1].textContent, /Recruiters · \+1 more/);
  const title = first.children.find(node => node.tag === 'title').textContent;
  assert.match(title, /Research, Recruiters, People contacted/);
  const badgeColor = first.children.find(node => node.attributes.class?.startsWith('collection-badge')).attributes.class;
  assert.equal(svgNodes(ui)[1].children.find(node => node.attributes.class?.startsWith('collection-badge')).attributes.class, badgeColor);
});

test('entities outside all collections are labeled explicitly', () => {
  const ui = setup();
  ui.context.state.entities.push({id: 'unassigned', name: 'Unassigned', type: 'PERSON'});
  ui.getElement('explore-collection').value = '';
  ui.context.renderGraph();
  const node = svgNodes(ui)[4];
  assert.equal(node.children.find(child => child.attributes.class === 'collection-label').textContent, 'No collection');
});

test('narrow maps keep matching memberships on one level and allow horizontal scrolling', () => {
  const ui = setup(); ui.getElement('graph').clientWidth = 280;
  ui.context.collections[1].entity_ids = [];
  ui.context.renderGraph();
  const cards = svgNodes(ui).map(node => node.children.find(child => child.tag === 'rect'));
  assert.equal(new Set(cards.map(card => card.attributes.y)).size, 1);
  const lefts = cards.map(card => Number(card.attributes.x));
  for (let i = 1; i < lefts.length; i++) assert.ok(lefts[i] - lefts[i - 1] >= 180);
  assert.ok(Number(ui.getElement('graph').children[0].attributes.width) > 280);
});

test('equal membership counts use separate bubbles on the same level', () => {
  const ui = setup(); ui.getElement('explore-collection').value = '';
  ui.context.collections[0].entity_ids = ['entity-0', 'entity-2'];
  ui.context.collections[1].entity_ids = ['entity-1', 'entity-3'];
  ui.context.renderGraph();
  const cards = svgNodes(ui).map(node => node.children.find(child => child.tag === 'rect'));
  assert.equal(cards[0].attributes.y, cards[2].attributes.y);
  assert.equal(cards[1].attributes.y, cards[3].attributes.y);
  assert.equal(cards[0].attributes.y, cards[1].attributes.y);
  assert.notEqual(cards[0].attributes.x, cards[1].attributes.x);
  const headings = ui.getElement('graph').children[0].children.filter(node => node.attributes.class === 'map-collection-heading');
  assert.equal(headings.length, 2);
  assert.match(headings[0].textContent, /Other research/);
  assert.match(headings[1].textContent, /Research/);
  assert.equal(ui.getElement('graph').children[0].children.filter(node => node.tag === 'line').length, 2);
});

test('multi-collection entities appear once and unassigned entities have their own level', () => {
  const ui = setup(); ui.getElement('explore-collection').value = '';
  ui.context.collections[1].entity_ids = ['entity-0', 'entity-3'];
  ui.context.state.entities.push({id: 'unassigned', name: 'Unassigned', type: 'PERSON'});
  ui.context.renderGraph();
  assert.equal(svgNodes(ui).length, 5);
  const cards = svgNodes(ui).map(node => node.children.find(child => child.tag === 'rect'));
  assert.equal(cards[0].attributes.y, cards[3].attributes.y);
  assert.notEqual(cards[0].attributes.y, cards[1].attributes.y);
  assert.ok(Number(cards[4].attributes.y) > Number(cards[1].attributes.y));
});

test('parents appear in a nested box above the remaining Family members', () => {
  const ui = setup();
  ui.context.collections.splice(0, ui.context.collections.length,
    {id: 'family', name: 'Family', entity_ids: ['entity-0', 'entity-1', 'entity-2', 'entity-3']},
    {id: 'parents', name: 'Parents', entity_ids: ['entity-0', 'entity-1']});
  ui.getElement('explore-collection').value = 'family';
  ui.context.renderGraph();
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, 'family', 600);
  const family = layout.frames.find(frame => frame.collection.id === 'family');
  const parents = layout.frames.find(frame => frame.collection.id === 'parents');
  assert.ok(parents.x > family.x);
  assert.ok(parents.y > family.y);
  assert.ok(parents.y + parents.height < family.y + family.height);
  assert.ok(layout.positions.get('entity-0').y < layout.positions.get('entity-2').y);
  assert.equal(layout.positions.get('entity-0').y, layout.positions.get('entity-1').y);
  assert.equal(svgNodes(ui).length, 4);
});

test('family filters keep other entities out even if they have more memberships', () => {
  const ui = setup();
  ui.context.collections.splice(0, ui.context.collections.length,
    {id: 'family', name: 'Family', entity_ids: ['entity-0', 'entity-1']},
    {id: 'parents', name: 'Parents', entity_ids: ['entity-0']},
    {id: 'outside', name: 'Outside', entity_ids: ['entity-2', 'entity-3']});
  ui.getElement('explore-collection').value = 'family';
  ui.context.renderGraph();
  assert.equal(svgNodes(ui).length, 2);
  const titles = svgNodes(ui).map(node => node.children.find(child => child.tag === 'title').textContent);
  assert.ok(titles.every(title => !title.includes('Entity 2') && !title.includes('Entity 3')));
});

test('collection count automatically orders bubbles without manual nesting or levels', () => {
  const ui = setup();
  ui.context.collections.splice(0, ui.context.collections.length,
    {id: 'family', name: 'Family', entity_ids: ['entity-0', 'entity-1', 'entity-2', 'entity-3']},
    {id: 'parents', name: 'Parents', entity_ids: ['entity-0', 'entity-1']},
    {id: 'extra', name: 'Extra', entity_ids: ['entity-0']});
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 600);
  assert.deepEqual(Array.from(layout.frames, frame => frame.membershipCount), [3, 2, 1]);
  assert.ok(layout.positions.get('entity-0').y < layout.positions.get('entity-1').y);
  assert.ok(layout.positions.get('entity-1').y < layout.positions.get('entity-2').y);
  assert.equal(layout.positions.get('entity-2').y, layout.positions.get('entity-3').y);
  assert.equal(layout.positions.size, 4);
});

test('changing memberships changes a persons level on the next draw', () => {
  const ui = setup(); ui.getElement('explore-collection').value = '';
  ui.context.collections[1].entity_ids = [];
  let layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 600);
  assert.equal(layout.positions.get('entity-0').y, layout.positions.get('entity-1').y);
  ui.context.collections[1].entity_ids.push('entity-0');
  layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 600);
  assert.ok(layout.positions.get('entity-0').y < layout.positions.get('entity-1').y);
});

test('each bubble and its entity cards are centered on their level', () => {
  const ui = setup();
  ui.context.collections.splice(0, ui.context.collections.length,
    {id: 'family', name: 'Family', entity_ids: ['entity-0', 'entity-1', 'entity-2', 'entity-3']},
    {id: 'parents', name: 'Parents', entity_ids: ['entity-0', 'entity-1']});
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, 'family', 1000, 700);
  layout.frames.filter(frame => !frame.outer).forEach(frame => {
    assert.equal(frame.x + frame.width / 2, layout.width / 2);
  });
  assert.equal((layout.positions.get('entity-0').x + layout.positions.get('entity-1').x) / 2, 500);
  assert.equal((layout.positions.get('entity-2').x + layout.positions.get('entity-3').x) / 2, 500);
  assert.ok(layout.positions.get('entity-0').y < layout.positions.get('entity-2').y);
  assert.equal(layout.height, 700);
});

test('several bubbles sharing a level have balanced margins on the map', () => {
  const ui = setup();
  ui.context.collections[0].entity_ids = ['entity-0', 'entity-1'];
  ui.context.collections[1].entity_ids = ['entity-2', 'entity-3'];
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 1400);
  const frames = layout.frames;
  assert.equal(frames[0].y, frames[1].y);
  assert.equal(frames[0].x, layout.width - frames[1].x - frames[1].width);
});

test('a collection link draws one line to the Parents bubble instead of both people', () => {
  const ui = setup();
  ui.context.collections.splice(0, ui.context.collections.length,
    {id: 'family', name: 'Family', entity_ids: ['entity-0', 'entity-1', 'entity-2', 'entity-3']},
    {id: 'parents', name: 'Parents', entity_ids: ['entity-0', 'entity-1']});
  ui.context.state.links = [{from_id: 'entity-2', to_id: null, to_collection_id: 'parents', relation: 'CHILD_OF'}];
  ui.getElement('explore-collection').value = 'family';
  ui.context.renderGraph();
  const lines = ui.getElement('graph').children[0].children.filter(node => node.tag === 'line');
  assert.equal(lines.length, 1);
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, 'family', 600, 460);
  const bubble = layout.frames.find(frame => frame.collection?.id === 'parents');
  assert.equal(lines[0].attributes.x2, layout.positions.get('entity-2').x);
  assert.equal(lines[0].attributes.y2, bubble.y + bubble.height);
  assert.equal(svgNodes(ui).length, 4);
  assert.equal(ui.context.connectionTargetName(ui.context.state.links[0]), 'Parents (collection)');
});

test('a collection spanning several bubbles gets one marker without duplicate entities', () => {
  const ui = setup();
  ui.context.collections.splice(0, ui.context.collections.length,
    {id: 'family', name: 'Family', entity_ids: ['entity-0', 'entity-1', 'entity-2', 'entity-3']},
    {id: 'parents', name: 'Parents', entity_ids: ['entity-0', 'entity-1']},
    {id: 'extra', name: 'Extra', entity_ids: ['entity-0']});
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 600);
  const points = ui.context.positionCollectionTargets(layout, ['parents']);
  assert.equal(points.size, 1);
  assert.equal(layout.frames.filter(frame => frame.targetMarker).length, 1);
  assert.equal(layout.positions.size, 4);
  assert.equal(layout.frames.find(frame => frame.targetMarker).name, 'Parents');
});

test('an empty target collection still has a single collection marker', () => {
  const ui = setup();
  ui.context.state.links = [{from_id: 'entity-0', to_collection_id: 'empty', relation: 'MEMBER_OF'}];
  ui.getElement('explore-collection').value = '';
  ui.context.renderGraph();
  assert.equal(ui.getElement('graph').children[0].children.filter(node => node.tag === 'line').length, 1);
  assert.equal(svgNodes(ui).length, 4);
});


test('collection connections choose the boundary nearest each source direction', () => {
  const ui = setup();
  const frame = {x: 100, y: 100, width: 200, height: 100};
  const cases = [
    [{x: 200, y: 300}, {x: 200, y: 200}],
    [{x: 200, y: 0}, {x: 200, y: 100}],
    [{x: 0, y: 150}, {x: 100, y: 150}],
    [{x: 400, y: 150}, {x: 300, y: 150}]
  ];
  cases.forEach(([source, expected]) => {
    const point = ui.context.nearestBubbleEdge(frame, source);
    assert.equal(point.x, expected.x); assert.equal(point.y, expected.y);
  });
});

test('diagonal collection connections meet the rounded corner rather than an invisible rectangle corner', () => {
  const ui = setup();
  const point = ui.context.nearestBubbleEdge({x: 0, y: 0, width: 200, height: 100}, {x: -10, y: -10});
  assert.ok(point.x > 0 && point.x < 26);
  assert.ok(point.y > 0 && point.y < 26);
  assert.ok(Math.abs(Math.hypot(point.x - 26, point.y - 26) - 26) < 0.000001);
});

test('sources inside a collection use its nearest border without invalid coordinates', () => {
  const ui = setup();
  const point = ui.context.nearestBubbleEdge({x: 0, y: 0, width: 200, height: 100}, {x: 80, y: 80});
  assert.equal(point.x, 80); assert.equal(point.y, 100);
  assert.equal(ui.context.nearestBubbleEdge(undefined, {x: 0, y: 0}), null);
});

test('explicit Parents and Children levels override matching membership counts', () => {
  const ui = setup();
  ui.context.collections.splice(0, ui.context.collections.length,
    {id: 'family', name: 'Family', entity_ids: ['entity-0', 'entity-1', 'entity-2', 'entity-3'], map_level: null},
    {id: 'parents', name: 'Parents', entity_ids: ['entity-0', 'entity-1'], map_level: 0},
    {id: 'children', name: 'Children', entity_ids: ['entity-2', 'entity-3'], map_level: 1});
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, 'family', 1000);
  assert.ok(layout.positions.get('entity-0').y < layout.positions.get('entity-2').y);
  assert.deepEqual(Array.from(layout.frames.filter(frame => !frame.outer), frame => frame.mapLevel), [0, 1]);
});

test('equal explicit levels keep bubbles side by side regardless of collection count', () => {
  const ui = setup();
  ui.context.collections[0].map_level = 0;
  ui.context.collections[1].map_level = 0;
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 1000);
  assert.equal(layout.positions.get('entity-0').y, layout.positions.get('entity-3').y);
});

test('multiple explicit memberships use the largest level and unset groups use zero in manual mode', () => {
  const ui = setup();
  ui.context.collections[0].map_level = 0;
  ui.context.collections[1].map_level = 2;
  const layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 1000);
  assert.ok(layout.positions.get('entity-0').y < layout.positions.get('entity-3').y);
  assert.deepEqual(Array.from(layout.frames, frame => frame.mapLevel), [0, 2]);
});

test('clearing explicit levels restores membership-based placement', () => {
  const ui = setup();
  ui.context.collections[0].map_level = 0;
  ui.context.collections[1].map_level = 2;
  let layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 1000);
  assert.ok(layout.positions.get('entity-3').y > layout.positions.get('entity-0').y);
  ui.context.collections.forEach(collection => { collection.map_level = null; });
  layout = ui.context.buildCollectionLayout(ui.context.state.entities, '', 1000);
  assert.ok(layout.positions.get('entity-3').y < layout.positions.get('entity-0').y);
});
