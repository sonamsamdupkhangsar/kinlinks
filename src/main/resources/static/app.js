'use strict';
const $ = id => document.getElementById(id);
let state = {entities: [], fields: [], links: [], suggestions: []};
let selectedId = null;
let detailVersion = 0;
let editingEntityId = null;
let groups = [];
let collections = [];
let selectedGroupId = null;
let sharingRecord = null;
const MAP_POSITIONS_KEY = 'connection-atlas-map-positions-v1';
let serverMapPositions = {};
function element(tag, text, className) {
  const item = document.createElement(tag);
  if (text !== undefined) item.textContent = text;
  if (className) item.className = className;
  return item;
}
function notice(message, error = false) {
  $('message').textContent = message;
  $('message').className = error ? 'error' : '';
}
async function api(path, data) {
  let options = {};
  if (data !== undefined) {
    const csrfResponse = await fetch('/api/csrf');
    if (csrfResponse.status === 401) { location.assign('/login.html'); throw new Error('Please sign in.'); }
    if (!csrfResponse.ok) throw new Error('Unable to verify your session. Open Account to check your access.');
    const csrf = await csrfResponse.json();
    options = {method: 'POST', headers: {'Content-Type': 'application/json', [csrf.header]: csrf.token}, body: JSON.stringify(data)};
  }
  const response = await fetch('/api' + path, options);
  if (response.status === 401) { location.assign('/login.html'); throw new Error('Please sign in.'); }
  if (response.status === 403) throw new Error('Access denied. Your session or permissions may have changed.');
  const body = await response.json().catch(() => ({}));
  if (!response.ok) throw new Error(body.message || body.detail || `Request failed (${response.status})`);
  return body;
}
function bindForm(id, action) {
  $(id).addEventListener('submit', async event => {
    event.preventDefault();
    const buttons = [...$(id).querySelectorAll('button[type=submit]')];
    buttons.forEach(button => button.disabled = true);
    try { await action(); } catch (error) { notice(error.message, true); }
    finally { buttons.forEach(button => button.disabled = false); }
  });
}
function switchTab(id) {
  document.querySelectorAll('.tab').forEach(tab => tab.hidden = tab.id !== id);
  document.querySelectorAll('[data-tab]').forEach(button => button.classList.toggle('active', button.dataset.tab === id));
}
document.querySelectorAll('[data-tab]').forEach(button => button.onclick = () => switchTab(button.dataset.tab));
document.querySelectorAll('[data-close]').forEach(button => button.onclick = () => $(button.dataset.close).close());
$('add-entity').onclick = () => {
  editingEntityId = null; $('entity-form').reset();
  renderMapLabelInputs([]);
  renderEntityCreateCollections();
  $('entity-create-collections').hidden = false;
  $('entity-form').querySelector('h2').textContent = 'Add entity';
  $('entity-form').querySelector('[type=submit]').textContent = 'Create entity';
  $('entity-dialog').showModal();
};
function renderEntityCreateCollections() {
  const options = $('entity-create-collection-options'); options.replaceChildren();
  if (!collections.length) {
    options.append(element('p', 'No collections yet. Create one in the Collections tab first.', 'caption'));
    return;
  }
  collections.forEach(collection => {
    const label = element('label'); const checkbox = element('input');
    checkbox.type = 'checkbox'; checkbox.value = collection.id;
    label.append(checkbox, document.createTextNode(collection.name)); options.append(label);
  });
}
function renderMapLabelInputs(labels) {
  const fields = $('entity-map-label-list'); fields.replaceChildren();
  (labels || []).slice(0, 20).forEach(label => addMapLabelInput(label));
}
function addMapLabelInput(value = '') {
  const row = element('div', undefined, 'map-label-input-row');
  const input = element('input'); input.type = 'text'; input.maxLength = 100;
  input.placeholder = 'Any label, such as Father'; input.value = value;
  const remove = element('button', '−'); remove.type = 'button';
  remove.setAttribute('aria-label', 'Remove label'); remove.title = 'Remove label';
  remove.onclick = () => row.remove();
  row.append(input, remove); $('entity-map-label-list').append(row);
}
$('add-entity-map-label').onclick = () => {
  if ($('entity-map-label-list').querySelectorAll('input').length >= 20) {
    return notice('An entity can have up to 20 labels.', true);
  }
  addMapLabelInput();
};
function fillEntitySelect(select, prompt = 'Select identity', collectionId = '') {
  const previous = select.value;
  select.replaceChildren();
  const empty = new Option(prompt, ''); empty.disabled = true; empty.selected = true; select.add(empty);
  entitiesForCollection(collectionId).forEach(entity => select.add(new Option(`${entity.name} · ${entity.type} · ${entity.id.slice(0, 6)}`, entity.id)));
  if ([...select.options].some(option => option.value === previous)) select.value = previous;
}
$('add-link').onclick = () => {
  if ((!state.entities.length && collections.length < 2) || (state.entities.length < 2 && !collections.length)) {
    return notice('Create two entities or a collection and another entity or collection to connect.');
  }
  $('link-source-type').value = 'ENTITY';
  $('graph').connectionMode = false;
  $('connect-map').textContent = 'Connect on map';
  $('connect-map').setAttribute('aria-pressed', 'false');
  $('graph').setAttribute('data-connection-mode', 'false');
  $('link-from-collection-filter').value = $('explore-collection').value;
  $('link-from-whole-collection').value = '';
  $('link-to-collection').value = '';
  fillEntitySelect($('link-from'), 'Select subject', $('link-from-collection-filter').value);
  $('link-target-type').value = 'ENTITY';
  updateConnectionSource();
  updateConnectionTarget();
  if (selectedId) $('link-from').value = selectedId;
  $('link-dialog').showModal();
};
async function reload() {
  const result = await Promise.all([api('/state'), api('/collections'), api('/map/positions')]);
  state = result[0]; collections = result[1];
  const remote = Object.fromEntries(result[2].map(position => [position.entity_id,
    {x: Number(position.x), y: Number(position.y)}]));
  const knownIds = new Set(state.entities.map(entity => entity.id));
  const legacy = Object.fromEntries(Object.entries(readLegacyMapPositions()).filter(([id, point]) =>
    knownIds.has(id) && Number.isFinite(Number(point?.x)) && Number.isFinite(Number(point?.y))
      && Math.abs(Number(point.x)) <= 100000 && Math.abs(Number(point.y)) <= 100000));
  serverMapPositions = {...legacy, ...remote};
  const migration = Object.entries(legacy).filter(([id]) => !Object.hasOwn(remote, id))
    .map(([entityId, point]) => ({entityId, x: Math.round(Number(point.x)), y: Math.round(Number(point.y))}));
  try {
    if (migration.length) await api('/map/positions', {positions: migration});
    if (typeof localStorage !== 'undefined') localStorage.removeItem(MAP_POSITIONS_KEY);
  } catch (error) {
    notice(`Browser-saved map positions could not sync yet: ${error.message}`, true);
  }
  renderCollections();
  if (!entitiesForCollection($('explore-collection').value).some(entity => entity.id === selectedId)) selectedId = null;
  renderEntities(); renderGraph(); renderFields(); renderSuggestions();
  await reloadGroups();
  await renderDetail();
}
function nameOf(id) { return state.entities.find(entity => entity.id === id)?.name || 'Unknown entity'; }
function renderEntities() {
  const query = $('search').value.toLowerCase().trim();
  const results = entitiesForCollection($('explore-collection').value).filter(entity => `${entity.name} ${entity.type} ${(entity.roles || []).join(" ")} ${entity.description}`.toLowerCase().includes(query));
  $('entity-list').replaceChildren();
  if (!results.length) $('entity-list').append(element('p', state.entities.length ? 'No matching entities.' : 'No entities yet. Add your first person, place, or organization.', 'empty'));
  results.forEach(entity => {
    const button = element('button', entity.name, 'entity-button' + (selectedId === entity.id ? ' selected' : ''));
    button.append(element('small', [entity.type, ...(entity.roles || [])].join(' · ')));
    if (entity.photo_version) {
      const photo = element('img', undefined, 'entity-avatar');
      photo.src = photoUrl(entity); photo.alt = ''; photo.loading = 'lazy';
      button.prepend(photo);
    }
    button.onclick = async () => {
      selectedId = entity.id; renderEntities(); renderGraph();
      try { await renderDetail(); } catch (error) { notice(error.message, true); }
    };
    $('entity-list').append(button);
  });
}
$('search').oninput = renderEntities;
function hidesSingletonCollectionFrame(frame, selectedCollectionId) {
  if (frame.outer || frame.targetMarker || frame.count !== 1) return false;
  return selectedCollectionId ? frame.membershipCount <= 1 : frame.membershipCount === 0;
}
function renderGraph() {
  const graph = $('graph'); graph.replaceChildren(); $('connections').replaceChildren();
  const visibleEntities = entitiesForCollection($('explore-collection').value);
  const visibleIds = new Set(visibleEntities.map(entity => entity.id));
  const collection = collections.find(item => item.id === $('explore-collection').value);
  $('selected-title').textContent = `${collection?.name || 'Your connection map'} · ${visibleEntities.length} entities`;
  if (!visibleEntities.length) {
    if (graph.style) graph.style.height = $('map-dialog')?.open === true ? '' : '460px';
    graph.append(element('div', 'No entities in this view. Add entities or select another collection.', 'empty')); return;
  }
  const links = state.links.filter(link => {
    const sourceCollection = link.from_collection_id
      ? collections.find(item => item.id === link.from_collection_id)
      : null;
    const targetCollection = link.to_collection_id
      ? collections.find(item => item.id === link.to_collection_id)
      : null;
    const sourceVisible = sourceCollection
      ? !collection || sourceCollection.id === collection.id || sourceCollection.entity_ids.some(id => visibleIds.has(id))
      : visibleIds.has(link.from_id);
    const targetVisible = targetCollection
      ? !collection || targetCollection.id === collection.id || targetCollection.entity_ids.some(id => visibleIds.has(id))
      : visibleIds.has(link.to_id);
    return sourceVisible && targetVisible;
  });
  const toggleConnections = $('toggle-connections');
  const showConnectionLines = graph.showConnectionLines !== false;
  toggleConnections.textContent = showConnectionLines ? 'Hide lines' : 'Show lines';
  toggleConnections.setAttribute('aria-pressed', String(showConnectionLines));
  $('connect-map').textContent = graph.connectionMode ? 'Cancel connect' : 'Connect on map';
  $('connect-map').setAttribute('aria-pressed', String(!!graph.connectionMode));
  graph.setAttribute('data-connection-mode', String(!!graph.connectionMode));
  $('open-connections').textContent = `Connections (${links.length})`;
  const nodes = visibleEntities;
  const memberships = new Map(nodes.map(node => [node.id, []]));
  collections.forEach(collection => {
    collection.entity_ids.forEach(entityId => memberships.get(entityId)?.push(collection));
  });
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  const viewportWidth = Math.max(graph.clientWidth, 250);
  const mapExpanded = $('map-dialog')?.open === true;
  const viewportHeight = mapExpanded ? Math.max(graph.clientHeight || 460, 320) : 460;
  const layout = buildCollectionLayout(nodes, collection?.id || '', viewportWidth, viewportHeight);
  const collectionPositions = positionCollectionTargets(layout, [...new Set(links.flatMap(link => [link.from_collection_id, link.to_collection_id]).filter(Boolean))]);
  const {width, height, positions} = layout;
  if (graph.style) graph.style.height = mapExpanded ? '' : `${height}px`;
  svg.setAttribute('width', width); svg.setAttribute('height', height);
  svg.setAttribute('viewBox', `${layout.minX} 0 ${width} ${height}`); svg.setAttribute('role', 'img'); svg.setAttribute('aria-label', `${nodes.length} entities in collection boxes, with ${links.length} connections. Connections are also listed below.`);
  layout.frames.forEach(frame => {
    if (frame.hiddenForNesting || hidesSingletonCollectionFrame(frame, collection?.id || '')) return;
    const frameGroup = document.createElementNS(ns, 'g');
    if (frame.collection?.id) {
      frameGroup.setAttribute('data-map-endpoint', 'COLLECTION');
      frameGroup.setAttribute('data-map-id', frame.collection.id);
    }
    const tone = frame.collection ? [...frame.collection.id].reduce((sum, letter) => sum + letter.charCodeAt(0), 0) % 6 : 'none';
    const background = document.createElementNS(ns, 'rect');
    Object.entries({x: frame.x, y: frame.y, width: frame.width, height: frame.height, rx: frame.outer ? 18 : 26,
      class: `map-collection-row tone-${tone}${frame.outer || frame.nestingDepth === 0 ? ' collection-boundary' : ''}${frame.nestingFrame ? ' nested-collection-frame' : ''}`}).forEach(([key, value]) => background.setAttribute(key, value));
    const heading = document.createElementNS(ns, 'text');
    heading.setAttribute('x', frame.x + 14); heading.setAttribute('y', frame.y + 24); heading.setAttribute('class', 'map-collection-heading');
    const limit = Math.max(12, Math.floor((frame.width - 100) / 8));
    heading.textContent = `${frame.name.length > limit ? frame.name.slice(0, limit - 1) + '…' : frame.name} · ${frame.count}`;
    const headingTitle = document.createElementNS(ns, 'title'); headingTitle.textContent = frame.fullMemberships || frame.name; heading.append(headingTitle);
    frameGroup.append(background, heading);
    if (!frame.outer) {
      const memberLabel = document.createElementNS(ns, 'text');
      memberLabel.setAttribute('x', frame.x + 14); memberLabel.setAttribute('y', frame.y + 44);
      memberLabel.setAttribute('class', 'collection-label');
      memberLabel.textContent = frame.targetMarker ? 'Collection endpoint'
        : `${frame.mapLevel === null ? '' : 'Level ' + frame.mapLevel + ' · '}${frame.membershipCount} ${frame.membershipCount === 1 ? 'collection' : 'collections'}`;
      frameGroup.append(memberLabel);
    }
    if (frame.collection?.id) {
      const connectHandle = document.createElementNS(ns, 'g');
      connectHandle.setAttribute('class', 'collection-connect-handle');
      connectHandle.setAttribute('role', 'button');
      connectHandle.setAttribute('aria-label', `Connect from ${frame.collection.name}`);
      const handleTitle = document.createElementNS(ns, 'title');
      handleTitle.textContent = `Drag from ${frame.collection.name} to another map item`;
      const handleCircle = document.createElementNS(ns, 'circle');
      Object.entries({cx: frame.x + frame.width - 18, cy: frame.y + 18, r: 10})
        .forEach(([key, value]) => handleCircle.setAttribute(key, value));
      const handleText = document.createElementNS(ns, 'text');
      handleText.setAttribute('x', frame.x + frame.width - 18);
      handleText.setAttribute('y', frame.y + 22);
      handleText.setAttribute('text-anchor', 'middle'); handleText.textContent = '↗';
      connectHandle.append(handleTitle, handleCircle, handleText);
      connectHandle.onpointerdown = event => {
        graph.connectionMode = true;
        $('connect-map').textContent = 'Cancel connect';
        $('connect-map').setAttribute('aria-pressed', 'true');
        graph.setAttribute('data-connection-mode', 'true');
        beginConnectionGesture(event, {type: 'COLLECTION', id: frame.collection.id,
          x: frame.x + frame.width / 2, y: frame.y + frame.height / 2}, svg, graph);
      };
      frameGroup.append(connectHandle);
    }
    if (!frame.targetMarker && frame.collection?.id && frame.entityIds?.length) {
      frameGroup.setAttribute('data-map-draggable', 'true');
    }
    frameGroup.onpointerdown = event => {
      if (graph.connectionMode && frame.collection?.id) {
        beginConnectionGesture(event, {type: 'COLLECTION', id: frame.collection.id,
          x: frame.x + frame.width / 2, y: frame.y + frame.height / 2}, svg, graph);
      } else if (!frame.targetMarker && frame.entityIds?.length) {
        beginMapDrag(event, frame.entityIds, svg, positions, graph, frameGroup);
      }
    };
    svg.append(frameGroup);
  });
  const definitions = document.createElementNS(ns, 'defs');
  const arrow = document.createElementNS(ns, 'marker');
  Object.entries({id: 'connection-arrow', viewBox: '0 0 8 8', refX: 7, refY: 4,
    markerWidth: 8, markerHeight: 8, orient: 'auto', markerUnits: 'userSpaceOnUse'})
    .forEach(([key, value]) => arrow.setAttribute(key, value));
  const arrowHead = document.createElementNS(ns, 'path'); arrowHead.setAttribute('d', 'M 0 0 L 8 4 L 0 8 z');
  arrowHead.setAttribute('fill', '#94a8c1'); arrow.append(arrowHead); definitions.append(arrow); svg.append(definitions);
  if (showConnectionLines) links.forEach(link => {
    const sourceFrame = link.from_collection_id
      ? collectionPositions.get(link.from_collection_id)?.frame
      : null;
    const targetFrame = link.to_collection_id
      ? collectionPositions.get(link.to_collection_id)?.frame
      : null;
    const selectedCollectionId = collection?.id || '';
    const sourceBox = sourceFrame
      ? connectionBounds(sourceFrame, positions, selectedCollectionId)
      : entityBounds(positions.get(link.from_id));
    const targetBox = targetFrame
      ? connectionBounds(targetFrame, positions, selectedCollectionId)
      : entityBounds(positions.get(link.to_id));
    if (!sourceBox || !targetBox) return;
    const route = orthogonalConnectionRoute(sourceBox, targetBox, link.from_anchor || 'AUTO', link.to_anchor || 'AUTO');
    const path = document.createElementNS(ns, 'path');
    path.setAttribute('d', route.path);
    path.setAttribute('class', 'connection-path');
    path.setAttribute('marker-end', 'url(#connection-arrow)');
    const label = document.createElementNS(ns, 'text');
    label.setAttribute('x', route.label.x);
    label.setAttribute('y', route.label.y);
    label.setAttribute('text-anchor', 'middle');
    label.setAttribute('class', 'connection-label');
    label.textContent = link.relation.length > 24 ? link.relation.slice(0, 22) + '…' : link.relation;
    const labelTitle = document.createElementNS(ns, 'title'); labelTitle.textContent = link.relation; label.append(labelTitle);
    svg.append(path, label);
  });
  nodes.forEach(node => {
    const {x, y} = positions.get(node.id); const group = document.createElementNS(ns, 'g');
    const rect = document.createElementNS(ns, 'rect');
    if (node.id === selectedId) rect.setAttribute('class', 'selected');
    Object.entries({x: x - 90, y: y - 44, width: 180, height: 92, rx: 9}).forEach(([key, value]) => rect.setAttribute(key, value));
    const memberCollections = memberships.get(node.id);
    const membershipText = memberCollections.length ? memberCollections.map(item => item.name).join(', ') : 'No collection';
    const mapLabels = Array.isArray(node.map_labels) ? node.map_labels.filter(label => typeof label === 'string' && label.trim())
      : node.map_label?.trim() ? [node.map_label.trim()] : [];
    const title = document.createElementNS(ns, 'title');
    title.textContent = `${node.name} (${node.type})\nCollections: ${membershipText}`
      + (mapLabels.length ? `\nLabels: ${mapLabels.join(', ')}` : '')
      + '\nDrag to move this entity.';
    group.append(title, rect);
    group.setAttribute('data-entity-id', node.id);
    group.setAttribute('data-map-draggable', 'true');
    group.setAttribute('data-map-endpoint', 'ENTITY');
    group.setAttribute('data-map-id', node.id);
    group.onpointerdown = event => {
      if (graph.connectionMode) {
        beginConnectionGesture(event, {type: 'ENTITY', id: node.id, x, y}, svg, graph);
      } else {
        beginMapDrag(event, [node.id], svg, positions, graph);
      }
    };
    if (node.photo_version) {
      const clipId = `entity-photo-${node.id}`;
      const definitions = document.createElementNS(ns, 'defs');
      const clip = document.createElementNS(ns, 'clipPath'); clip.setAttribute('id', clipId);
      const circle = document.createElementNS(ns, 'circle');
      Object.entries({cx: x - 59, cy: y + 2, r: 19}).forEach(([key, value]) => circle.setAttribute(key, value));
      clip.append(circle); definitions.append(clip); group.append(definitions);
      const photo = document.createElementNS(ns, 'image');
      Object.entries({x: x - 78, y: y - 17, width: 38, height: 38,
        href: photoUrl(node), preserveAspectRatio: 'xMidYMid slice', 'clip-path': `url(#${clipId})`})
        .forEach(([key, value]) => photo.setAttribute(key, value));
      group.append(photo);
    }
    const text = document.createElementNS(ns, 'text');
    text.setAttribute('x', node.photo_version ? x + 21 : x);
    text.setAttribute('y', y + 7);
    text.setAttribute('text-anchor', 'middle');
    const maxNameLength = node.photo_version ? 15 : 21;
    text.textContent = node.name.length > maxNameLength ? node.name.slice(0, maxNameLength - 2) + '…' : node.name;
    group.append(text);
    const visibleLabels = mapLabels.length > 3
      ? [...mapLabels.slice(0, 2), `+${mapLabels.length - 2}`] : mapLabels;
    visibleLabels.forEach((value, index) => {
      const displayedLabel = value.length > 14 ? value.slice(0, 13) + '…' : value;
      const badgeWidth = Math.min(96, displayedLabel.length * 5.5 + 14);
      const badgeY = y - 41 + index * 13;
      const badge = document.createElementNS(ns, 'rect');
      Object.entries({x: x + 82 - badgeWidth, y: badgeY, width: badgeWidth, height: 12, rx: 6,
        class: 'entity-map-label-badge'}).forEach(([key, value]) => badge.setAttribute(key, value));
      const labelText = document.createElementNS(ns, 'text');
      labelText.setAttribute('x', x + 75); labelText.setAttribute('y', badgeY + 9);
      labelText.setAttribute('text-anchor', 'end'); labelText.setAttribute('class', 'entity-map-label');
      labelText.textContent = displayedLabel;
      const labelTitle = document.createElementNS(ns, 'title');
      labelTitle.textContent = mapLabels.join(', '); labelText.append(labelTitle);
      group.append(badge, labelText);
    });
    group.onclick = () => {
      if (graph.suppressMapClick) return;
      selectedId = node.id; renderEntities(); renderGraph(); renderDetail().catch(error => notice(error.message, true));
      if (node.can_edit) openEntityEditor(node.id);
    };
    svg.append(group);
  });
  graph.append(svg);
  if (height > (graph.clientHeight || 460) || width > viewportWidth) $('connections').append(element('p', `All ${nodes.length} entities are in the map. Scroll inside the map to see more rows and members.`, 'caption'));
  $('connections').append(element('p', 'Collection Map levels also nest collection boxes: lower levels wrap higher-level collections when their members are contained within them. Entities sit in their deepest collection. Map levels control vertical order; entity levels override collection levels. Lower Map order numbers appear farther left. Lines come from saved relationships.', 'caption'));
  if (!links.length) $('connections').append(element('p', 'No connections in this view yet.', 'muted'));
  links.forEach(link => {
    const button = element('button', `${connectionSourceName(link)} → ${link.relation} → ${connectionTargetName(link)}`, 'connection');
    button.onclick = () => { $('connections-dialog').close(); showEvidence(link); };
    $('connections').append(button);
  });
}
function buildCollectionLayout(nodes, collectionId, viewportWidth, viewportHeight = 320) {
  const orderedCollections = [...collections].sort((left, right) => left.name.localeCompare(right.name) || left.id.localeCompare(right.id));
  const selectedCollection = collections.find(item => item.id === collectionId);
  const manualLevels = nodes.some(node => Number.isInteger(node.map_level)
    || orderedCollections.some(item => item.entity_ids.includes(node.id) && Number.isInteger(item.map_level)));
  const groups = new Map();
  nodes.forEach(node => {
    const members = orderedCollections.filter(item => item.entity_ids.includes(node.id));
    const entityLevel = Number.isInteger(node.map_level) ? node.map_level : null;
    const configuredLevels = members.filter(item => Number.isInteger(item.map_level)).map(item => item.map_level);
    const explicitLevel = entityLevel ?? (configuredLevels.length ? Math.max(...configuredLevels) : null);
    const layoutLevel = manualLevels ? explicitLevel ?? 0 : -members.length;
    // Group by the effective level so explicit and inherited equal levels share a bubble.
    const key = JSON.stringify([members.map(item => item.id), layoutLevel]);
    if (!groups.has(key)) {
      const extra = members.filter(item => item.id !== collectionId);
      const name = selectedCollection
        ? extra.length ? extra.map(item => item.name).join(' + ') : `${selectedCollection.name} only`
        : members.length ? members.map(item => item.name).join(' + ') : 'No collection';
      groups.set(key, {name, memberships: members, collection: extra[0] || members[0], nodes: [],
        explicitLevel: manualLevels ? layoutLevel : null, layoutLevel});
    }
    groups.get(key).nodes.push(node);
  });
  const levels = new Map();
  const groupMapOrder = group => {
    const entityOrders = group.nodes.map(node => node.map_order).filter(Number.isInteger);
    const orders = entityOrders.length ? entityOrders
      : group.memberships.map(collection => collection.map_order).filter(Number.isInteger);
    return orders.length ? orders.reduce((sum, order) => sum + order, 0) / orders.length : null;
  };
  [...groups.values()].sort((left, right) => {
    if (left.layoutLevel !== right.layoutLevel) return left.layoutLevel - right.layoutLevel;
    const leftOrder = groupMapOrder(left), rightOrder = groupMapOrder(right);
    if (leftOrder !== null || rightOrder !== null) {
      if (leftOrder === null) return 1;
      if (rightOrder === null) return -1;
      if (leftOrder !== rightOrder) return leftOrder - rightOrder;
    }
    return left.name.localeCompare(right.name);
  })
    .forEach(group => {
      if (!levels.has(group.layoutLevel)) levels.set(group.layoutLevel, []);
      levels.get(group.layoutLevel).push(group);
    });
  const inset = selectedCollection ? 24 : 8;
  const levelRows = [...levels.values()];
  const collectionGap = 64;
  const levelStep = 248;
  const groupWidth = group => Math.max(242, group.nodes.length * 210 + 32);
  const rowWidth = row => row.reduce((total, group) => total + groupWidth(group), 0) + Math.max(0, row.length - 1) * collectionGap;
  let width = Math.max(viewportWidth, ...levelRows.map(row => rowWidth(row) + inset * 2));
  const headerHeight = selectedCollection ? 52 : 8;
  const contentHeight = Math.max(0, levelRows.length * levelStep - collectionGap);
  let height = Math.max(viewportHeight, headerHeight + contentHeight + 16);
  const top = headerHeight + Math.max(0, (height - headerHeight - 16 - contentHeight) / 2);
  const positions = new Map(); const frames = [];
  if (selectedCollection) frames.push({collection: selectedCollection, name: selectedCollection.name,
    x: 8, y: 8, width: width - 16, height: height - 16, count: nodes.length, outer: true, entityIds: nodes.map(node => node.id)});
  levelRows.forEach((row, rowIndex) => {
    let cursor = (width - rowWidth(row)) / 2;
    row.forEach(group => {
      const y = top + rowIndex * levelStep;
      const frame = {collection: group.collection, name: group.name, x: cursor, y, width: groupWidth(group),
        height: 176, count: group.nodes.length, membershipCount: group.memberships.length, mapLevel: manualLevels ? group.layoutLevel : null,
        entityIds: group.nodes.map(node => node.id), fullMemberships: group.memberships.map(item => item.name).join(', ') || 'No collection',
        hiddenForNesting: group.memberships.length > 0 && group.memberships.every(item => Number.isInteger(item.map_level))};
      frames.push(frame);
      group.nodes.forEach((node, index) => positions.set(node.id, {x: cursor + frame.width / 2 + (index - (group.nodes.length - 1) / 2) * 210, y: y + 110}));
      cursor += frame.width + collectionGap;
    });
  });

  // Keep straight relationship lines from crossing by ordering each bubble's
  // members toward the horizontal positions of the things they connect to.
  groups.forEach(group => {
    const frame = frames.find(candidate => !candidate.outer
      && candidate.entityIds?.length === group.nodes.length
      && candidate.entityIds.every(id => group.nodes.some(node => node.id === id)));
    if (!frame || group.nodes.length < 2) return;
    const slots = group.nodes.map(node => positions.get(node.id).x).sort((left, right) => left - right);
    const targetCenter = link => {
      if (link.to_collection_id) {
        const target = collections.find(item => item.id === link.to_collection_id);
        if (!target) return null;
        const targetIds = new Set(target.entity_ids);
        const targetFrame = frames.find(candidate => !candidate.outer
          && candidate.entityIds?.length === targetIds.size
          && candidate.entityIds.every(id => targetIds.has(id)));
        return targetFrame ? targetFrame.x + targetFrame.width / 2 : null;
      }
      return positions.get(link.to_id)?.x ?? null;
    };
    const ordered = group.nodes.map((node, index) => {
      const destinations = state.links.filter(link => link.from_id === node.id)
        .map(targetCenter).filter(value => value !== null);
      const preferredX = destinations.length
        ? destinations.reduce((sum, value) => sum + value, 0) / destinations.length
        : positions.get(node.id).x;
      return {node, preferredX, originalX: positions.get(node.id).x,
        mapOrder: Number.isInteger(node.map_order) ? node.map_order : null, index};
    }).sort((left, right) => {
      if (left.mapOrder !== null || right.mapOrder !== null) {
        if (left.mapOrder === null) return 1;
        if (right.mapOrder === null) return -1;
        if (left.mapOrder !== right.mapOrder) return left.mapOrder - right.mapOrder;
      }
      return left.preferredX - right.preferredX || left.originalX - right.originalX || left.index - right.index;
    });
    ordered.forEach((item, index) => {
      positions.get(item.node.id).x = slots[index];
    });
    frame.entityIds = ordered.map(item => item.node.id);
  });

  const savedPositions = readMapPositions();
  positions.forEach((point, entityId) => {
    const saved = savedPositions[entityId];
    if (Number.isFinite(saved?.x) && Number.isFinite(saved?.y)) {
      point.x = saved.x;
      point.y = saved.y;
    }
  });
  groups.forEach(group => {
    const positionedNodes = group.nodes.filter(node => savedPositions[node.id]);
    if (!positionedNodes.length) return;
    const newNodes = group.nodes.filter(node => !savedPositions[node.id])
      .sort((left, right) => (left.map_order ?? Number.MAX_SAFE_INTEGER) - (right.map_order ?? Number.MAX_SAFE_INTEGER)
        || left.name.localeCompare(right.name));
    const rightmost = Math.max(...positionedNodes.map(node => positions.get(node.id).x));
    const averageY = Math.round(positionedNodes.reduce((sum, node) => sum + positions.get(node.id).y, 0) / positionedNodes.length);
    newNodes.forEach((node, index) => {
      positions.set(node.id, {x: rightmost + 210 * (index + 1), y: averageY});
    });
    const frame = frames.find(candidate => !candidate.outer
      && candidate.entityIds?.length === group.nodes.length
      && candidate.entityIds.every(id => group.nodes.some(node => node.id === id)));
    if (!frame) return;
    const points = group.nodes.map(node => positions.get(node.id));
    const minX = Math.min(...points.map(point => point.x));
    const maxX = Math.max(...points.map(point => point.x));
    const minY = Math.min(...points.map(point => point.y));
    const maxY = Math.max(...points.map(point => point.y));
    frame.x = minX - 121;
    frame.y = Math.max(headerHeight, minY - 110);
    frame.width = Math.max(242, maxX - minX + 242);
    frame.height = Math.max(176, maxY - minY + 176);
  });
  // When collections have explicit levels, draw one frame per collection.
  // A collection with a lower level wraps higher-level collections whose
  // members are a subset of its own members. Entities remain in the deepest
  // collection frame that contains them.
  const nestedCollections = orderedCollections.filter(item => Number.isInteger(item.map_level)
    && item.id !== collectionId).sort((left, right) => left.map_level - right.map_level
      || left.name.localeCompare(right.name) || left.id.localeCompare(right.id));
  nestedCollections.forEach(item => {
    const entityIds = item.entity_ids.filter(entityId => positions.has(entityId));
    if (!entityIds.length) return;
    const points = entityIds.map(entityId => positions.get(entityId));
    const minX = Math.min(...points.map(point => point.x - 90));
    const maxX = Math.max(...points.map(point => point.x + 90));
    const minY = Math.min(...points.map(point => point.y - 46));
    const maxY = Math.max(...points.map(point => point.y + 46));
    const nestingDepth = nestedCollections.filter(parent => parent.id !== item.id
      && parent.map_level < item.map_level
      && parent.entity_ids.length >= item.entity_ids.length
      && item.entity_ids.every(entityId => parent.entity_ids.includes(entityId))).length;
    const deepestDepth = nestedCollections.filter(child => child.map_level > item.map_level
      && child.entity_ids.length <= item.entity_ids.length
      && child.entity_ids.every(entityId => item.entity_ids.includes(entityId))).length;
    const inset = 14 + deepestDepth * 18;
    const frame = {collection: item, name: item.name, x: minX - inset, y: minY - 68 - deepestDepth * 18,
      width: Math.max(220, maxX - minX + inset * 2), height: Math.max(146, maxY - minY + 82 + deepestDepth * 18),
      count: entityIds.length, membershipCount: 1, mapLevel: item.map_level, entityIds,
      nestingFrame: true, nestingDepth};
    frames.push(frame);
  });
  const mapFrames = frames.filter(frame => !frame.outer);
  const maxRight = Math.max(0, ...mapFrames.map(frame => frame.x + frame.width));
  const maxBottom = Math.max(0, ...mapFrames.map(frame => frame.y + frame.height));
  const outerFrames = frames.filter(frame => frame.outer);
  const contentLeft = Math.min(...mapFrames.map(frame => frame.x), ...[...positions.values()].map(point => point.x - 90));
  const minX = Math.min(0, contentLeft - (outerFrames.length ? 24 : 0));
  width = Math.max(width, maxRight - minX + 24);
  height = Math.max(height, maxBottom + 24);
  outerFrames.forEach(frame => {
    frame.x = minX + 8;
    frame.width = Math.max(frame.width, width - 16);
    frame.height = Math.max(frame.height, maxBottom + 16);
  });
  return {width, height, minX, positions, frames};
}
function connectionSourceName(link) {
  return link.from_collection_id
    ? `${collections.find(item => item.id === link.from_collection_id)?.name || 'Collection'} (collection)`
    : nameOf(link.from_id);
}
function connectionTargetName(link) {
  return link.to_collection_id
    ? `${collections.find(item => item.id === link.to_collection_id)?.name || 'Collection'} (collection)`
    : nameOf(link.to_id);
}
function positionCollectionTargets(layout, targetIds) {
  const points = new Map(); const missing = [];
  targetIds.forEach(id => {
    const target = collections.find(item => item.id === id); if (!target) return;
    const ids = new Set(target.entity_ids);
    const candidates = layout.frames.filter(frame => !frame.hiddenForNesting && ids.size > 0 && frame.entityIds?.length === ids.size
      && frame.entityIds.every(entityId => ids.has(entityId)));
    const exact = candidates.find(frame => frame.collection?.id === id) || candidates[0];
    if (exact) points.set(id, {frame: exact}); else missing.push(target);
  });
  if (missing.length) {
    const columns = Math.max(1, Math.floor(layout.width / 236));
    const space = Math.ceil(missing.length / columns) * 100;
    layout.frames.forEach(frame => { frame.y += space; });
    layout.positions.forEach(point => { point.y += space; });
    layout.height += space;
    missing.forEach((target, index) => {
      const row = Math.floor(index / columns); const offset = index % columns;
      const rowCount = Math.min(columns, missing.length - row * columns);
      const x = layout.minX + (layout.width - rowCount * 236) / 2 + offset * 236 + 8;
      const frame = {collection: target, name: target.name, x, y: row * 100 + 8, width: 220, height: 80,
        count: target.entity_ids.length, targetMarker: true};
      layout.frames.push(frame); points.set(target.id, {frame});
    });
  }
  return points;
}
function nearestBubbleEdge(frame, source) {
  if (!frame || !source) return null;
  const left = frame.x, right = left + frame.width, top = frame.y, bottom = top + frame.height;
  let point = {x: Math.max(left, Math.min(right, source.x)), y: Math.max(top, Math.min(bottom, source.y))};
  if (source.x >= left && source.x <= right && source.y >= top && source.y <= bottom) {
    const edges = [
      {x: source.x, y: top, distance: source.y - top},
      {x: source.x, y: bottom, distance: bottom - source.y},
      {x: left, y: source.y, distance: source.x - left},
      {x: right, y: source.y, distance: right - source.x}
    ];
    const closest = edges.reduce((best, edge) => edge.distance < best.distance ? edge : best);
    point = {x: closest.x, y: closest.y};
  }
  const radius = Math.min(frame.outer ? 18 : 26, frame.width / 2, frame.height / 2);
  const cornerX = point.x < left + radius ? left + radius : point.x > right - radius ? right - radius : null;
  const cornerY = point.y < top + radius ? top + radius : point.y > bottom - radius ? bottom - radius : null;
  if (cornerX !== null && cornerY !== null) {
    const dx = source.x - cornerX, dy = source.y - cornerY;
    const distance = Math.hypot(dx, dy);
    if (distance > 0) point = {x: cornerX + radius * dx / distance, y: cornerY + radius * dy / distance};
  }
  return point;
}
function entityBoundaryPoint(target, source) {
  if (!target || !source) return null;
  const dx = source.x - target.x;
  const dy = source.y - target.y;
  if (dx === 0 && dy === 0) return target;
  const horizontalScale = dx === 0 ? Infinity : 90 / Math.abs(dx);
  const verticalScale = dy === 0 ? Infinity : 46 / Math.abs(dy);
  const scale = Math.min(horizontalScale, verticalScale);
  return {x: target.x + dx * scale, y: target.y + dy * scale};
}
function readLegacyMapPositions() {
  if (typeof localStorage === 'undefined') return {};
  try {
    const saved = JSON.parse(localStorage.getItem(MAP_POSITIONS_KEY) || '{}');
    return saved && typeof saved === 'object' ? saved : {};
  } catch (error) {
    return {};
  }
}
function readMapPositions() { return serverMapPositions; }
function beginMapDrag(event, entityIds, svg, positions, graph, frameGroup = null) {
  if (event.button !== 0 || !entityIds.length) return;
  event.preventDefault();
  const svgBounds = svg.getBoundingClientRect();
  const scaleX = Number(svg.getAttribute('width')) / svgBounds.width;
  const scaleY = Number(svg.getAttribute('height')) / svgBounds.height;
  const startX = event.clientX, startY = event.clientY;
  const originals = entityIds.map(entityId => ({entityId, ...positions.get(entityId)}));
  let deltaX = 0, deltaY = 0, moved = false;

  function clearTransforms() {
    svg.querySelectorAll('[data-entity-id]').forEach(group => group.removeAttribute('transform'));
    if (frameGroup) frameGroup.removeAttribute('transform');
  }

  function move(moveEvent) {
    if (moveEvent.pointerId !== event.pointerId) return;
    deltaX = (moveEvent.clientX - startX) * scaleX;
    deltaY = (moveEvent.clientY - startY) * scaleY;
    if (!moved && Math.hypot(deltaX, deltaY) < 4) return;
    moved = true;
    const movingIds = new Set(entityIds);
    svg.querySelectorAll('[data-entity-id]').forEach(group => {
      if (movingIds.has(group.getAttribute('data-entity-id'))) {
        group.setAttribute('transform', `translate(${deltaX}, ${deltaY})`);
      }
    });
    if (frameGroup) frameGroup.setAttribute('transform', `translate(${deltaX}, ${deltaY})`);
  }

  function finish(finishEvent, save) {
    if (finishEvent.pointerId !== event.pointerId) return;
    window.removeEventListener('pointermove', move);
    window.removeEventListener('pointerup', finishPointer);
    window.removeEventListener('pointercancel', cancelPointer);
    if (!moved || !save) {
      clearTransforms();
      return;
    }
    const updates = [];
    originals.forEach(point => {
      const position = {
        x: Math.round(point.x + deltaX),
        y: Math.max(130, Math.round(point.y + deltaY))
      };
      serverMapPositions[point.entityId] = position;
      updates.push({entityId: point.entityId, ...position});
    });
    api('/map/positions', {positions: updates}).catch(error =>
      notice(`Map positions could not be saved to your account: ${error.message}`, true));
    graph.suppressMapClick = true;
    setTimeout(() => { graph.suppressMapClick = false; }, 0);
    renderGraph();
  }

  function finishPointer(finishEvent) { finish(finishEvent, true); }
  function cancelPointer(finishEvent) { finish(finishEvent, false); }
  window.addEventListener('pointermove', move);
  window.addEventListener('pointerup', finishPointer);
  window.addEventListener('pointercancel', cancelPointer);
}
function beginConnectionGesture(event, source, svg, graph) {
  if (event.button !== 0) return;
  event.preventDefault();
  event.stopPropagation();
  const svgBounds = svg.getBoundingClientRect();
  const scaleX = Number(svg.getAttribute('width')) / svgBounds.width;
  const scaleY = Number(svg.getAttribute('height')) / svgBounds.height;
  const startX = event.clientX, startY = event.clientY;
  const line = document.createElementNS('http://www.w3.org/2000/svg', 'line');
  Object.entries({x1: source.x, y1: source.y, x2: source.x, y2: source.y,
    class: 'pending-connection', 'marker-end': 'url(#connection-arrow)'})
    .forEach(([key, value]) => line.setAttribute(key, value));
  svg.append(line);

  function move(moveEvent) {
    if (moveEvent.pointerId !== event.pointerId) return;
    line.setAttribute('x2', source.x + (moveEvent.clientX - startX) * scaleX);
    line.setAttribute('y2', source.y + (moveEvent.clientY - startY) * scaleY);
  }

  function finish(finishEvent) {
    if (finishEvent.pointerId !== event.pointerId) return;
    window.removeEventListener('pointermove', move);
    window.removeEventListener('pointerup', finish);
    window.removeEventListener('pointercancel', cancel);
    line.remove();
    const targetElement = document.elementFromPoint(finishEvent.clientX, finishEvent.clientY)
      ?.closest('[data-map-endpoint][data-map-id]');
    if (!targetElement) return;
    const target = {type: targetElement.getAttribute('data-map-endpoint'), id: targetElement.getAttribute('data-map-id')};
    if (source.type === target.type && source.id === target.id) return;
    graph.connectionMode = false;
    $('connect-map').textContent = 'Connect on map';
    $('connect-map').setAttribute('aria-pressed', 'false');
    graph.setAttribute('data-connection-mode', 'false');
    openMapConnection(source, target);
  }

  function cancel(cancelEvent) {
    if (cancelEvent.pointerId !== event.pointerId) return;
    window.removeEventListener('pointermove', move);
    window.removeEventListener('pointerup', finish);
    window.removeEventListener('pointercancel', cancel);
    line.remove();
  }

  window.addEventListener('pointermove', move);
  window.addEventListener('pointerup', finish);
  window.addEventListener('pointercancel', cancel);
}
function collectionBoundaryPoint(frame, toward, positions) {
  if (!frame || !toward) return null;
  const selectedCollectionId = $('explore-collection').value;
  if (hidesSingletonCollectionFrame(frame, selectedCollectionId) && frame.entityIds?.length === 1) {
    return entityBoundaryPoint(positions.get(frame.entityIds[0]), toward);
  }
  return nearestBubbleEdge(frame, toward);
}
function entityBounds(position) {
  if (!position) return null;
  return {x: position.x - 90, y: position.y - 46, width: 180, height: 92};
}
function connectionBounds(frame, positions, selectedCollectionId) {
  if (!hidesSingletonCollectionFrame(frame, selectedCollectionId)) {
    return {x: frame.x, y: frame.y, width: frame.width, height: frame.height};
  }
  return entityBounds(positions.get(frame.entityIds[0]));
}
function orthogonalConnectionRoute(source, target, sourceAnchor = 'AUTO', targetAnchor = 'AUTO') {
  const sourceCenter = {x: source.x + source.width / 2, y: source.y + source.height / 2};
  const targetCenter = {x: target.x + target.width / 2, y: target.y + target.height / 2};
  const horizontal = Math.abs(targetCenter.x - sourceCenter.x) >= Math.abs(targetCenter.y - sourceCenter.y);
  const autoSource = horizontal ? (targetCenter.x >= sourceCenter.x ? 'RIGHT' : 'LEFT')
    : (targetCenter.y >= sourceCenter.y ? 'BOTTOM' : 'TOP');
  const autoTarget = horizontal ? (targetCenter.x >= sourceCenter.x ? 'LEFT' : 'RIGHT')
    : (targetCenter.y >= sourceCenter.y ? 'TOP' : 'BOTTOM');
  const sourceSide = sourceAnchor === 'AUTO' ? autoSource : sourceAnchor;
  const targetSide = targetAnchor === 'AUTO' ? autoTarget : targetAnchor;
  const port = (box, side) => ({
    LEFT: {x: box.x, y: box.y + box.height / 2},
    RIGHT: {x: box.x + box.width, y: box.y + box.height / 2},
    TOP: {x: box.x + box.width / 2, y: box.y},
    BOTTOM: {x: box.x + box.width / 2, y: box.y + box.height}
  })[side];
  const start = port(source, sourceSide), end = port(target, targetSide);
  const sourceHorizontal = sourceSide === 'LEFT' || sourceSide === 'RIGHT';
  const targetHorizontal = targetSide === 'LEFT' || targetSide === 'RIGHT';
  let points;
  if (sourceHorizontal && targetHorizontal) {
    const middleX = (start.x + end.x) / 2;
    points = [start, {x: middleX, y: start.y}, {x: middleX, y: end.y}, end];
  } else if (!sourceHorizontal && !targetHorizontal) {
    const middleY = (start.y + end.y) / 2;
    points = [start, {x: start.x, y: middleY}, {x: end.x, y: middleY}, end];
  } else if (sourceHorizontal) {
    points = [start, {x: end.x, y: start.y}, end];
  } else {
    points = [start, {x: start.x, y: end.y}, end];
  }
  points = points.filter((point, index) => index === 0
    || point.x !== points[index - 1].x || point.y !== points[index - 1].y);
  const routeLength = points.slice(1).reduce((sum, point, index) => {
    const previous = points[index];
    return sum + Math.hypot(point.x - previous.x, point.y - previous.y);
  }, 0);
  let remaining = routeLength / 2;
  let label = {x: sourceCenter.x, y: sourceCenter.y};
  for (let index = 1; index < points.length; index++) {
    const previous = points[index - 1], point = points[index];
    const length = Math.hypot(point.x - previous.x, point.y - previous.y);
    if (remaining <= length) {
      const fraction = length ? remaining / length : 0;
      const middle = {x: previous.x + (point.x - previous.x) * fraction,
        y: previous.y + (point.y - previous.y) * fraction};
      label = point.x === previous.x ? {x: middle.x + 9, y: middle.y + 4} : {x: middle.x, y: middle.y - 6};
      break;
    }
    remaining -= length;
  }
  const path = points.map((point, index) => `${index === 0 ? 'M' : 'L'} ${point.x} ${point.y}`).join(' ');
  return {path, label};
}
const mapWorkspace = $('graph').closest('.workspace');
const mapHome = mapWorkspace.parentNode;
const mapNextSibling = mapWorkspace.nextSibling;
$('toggle-connections').onclick = () => {
  const graph = $('graph');
  graph.showConnectionLines = graph.showConnectionLines === false;
  renderGraph();
};
$('connect-map').onclick = () => {
  const graph = $('graph');
  graph.connectionMode = !graph.connectionMode;
  $('connect-map').textContent = graph.connectionMode ? 'Cancel connect' : 'Connect on map';
  $('connect-map').setAttribute('aria-pressed', String(!!graph.connectionMode));
  graph.setAttribute('data-connection-mode', String(!!graph.connectionMode));
  notice(graph.connectionMode ? 'Drag from a map item to another item to start a connection.' : 'Map connection mode cancelled.');
  renderGraph();
};
$('reset-map-layout').onclick = async () => {
  try {
    await api('/map/positions/reset', {});
    serverMapPositions = {};
    if (typeof localStorage !== 'undefined') localStorage.removeItem(MAP_POSITIONS_KEY);
    renderGraph();
    notice('Map positions reset to the automatic layout.');
  } catch (error) { notice(error.message, true); }
};
$('open-connections').onclick = () => $('connections-dialog').showModal();
$('expand-map').onclick = () => {
  const dialog = $('map-dialog');
  if (dialog.open) { dialog.close(); return; }
  dialog.append(mapWorkspace);
  $('expand-map').textContent = 'Restore map';
  $('expand-map').setAttribute('aria-expanded', 'true');
  dialog.showModal();
  renderGraph();
};
$('map-dialog').addEventListener('close', () => {
  mapHome.insertBefore(mapWorkspace, mapNextSibling);
  $('expand-map').textContent = 'Expand map';
  $('expand-map').setAttribute('aria-expanded', 'false');
  renderGraph();
  $('expand-map').focus();
});
new ResizeObserver(() => renderGraph()).observe($('graph'));
function showEvidence(link) {
  const content = $('evidence-content'); content.replaceChildren();
  content.append(element('p', `${connectionSourceName(link)} → ${link.relation} → ${connectionTargetName(link)}`));
  content.append(element('blockquote', link.evidence));
  content.append(element('p', 'When: ' + (link.occurred || 'Not specified')));
  if (link.from_collection_id) {
    const source = collections.find(item => item.id === link.from_collection_id);
    content.append(element('p', 'Current source members: ' + (source?.entity_ids.map(nameOf).join(', ') || 'No accessible members'), 'caption'));
    content.append(element('p', 'This connection starts from the collection as a whole and follows its membership.', 'caption'));
  }
  if (link.to_collection_id) {
    const target = collections.find(item => item.id === link.to_collection_id);
    content.append(element('p', 'Current members: ' + (target?.entity_ids.map(nameOf).join(', ') || 'No accessible members'), 'caption'));
    content.append(element('p', 'This connection targets the collection as a whole and follows its membership. Collections are personal, so this connection is visible only to you.', 'caption'));
  }
  if (link.source_url) { const anchor = element('a', link.source_url); anchor.href = link.source_url; anchor.target = '_blank'; anchor.rel = 'noopener noreferrer'; content.append(anchor); }
  if (link.can_manage) {
    const anchorForm = element('form');
    const anchorChoices = [['AUTO', 'Automatic'], ['TOP', 'Top edge'], ['RIGHT', 'Right edge'], ['BOTTOM', 'Bottom edge'], ['LEFT', 'Left edge']];
    const fromLabel = element('label', 'Attach from');
    const fromSelect = element('select'); fromSelect.id = 'saved-link-from-anchor';
    anchorChoices.forEach(([value, label]) => { const option = element('option', label); option.value = value; fromSelect.append(option); });
    fromSelect.value = link.from_anchor || 'AUTO'; fromLabel.htmlFor = fromSelect.id;
    const toLabel = element('label', 'Attach to');
    const toSelect = element('select'); toSelect.id = 'saved-link-to-anchor';
    anchorChoices.forEach(([value, label]) => { const option = element('option', label); option.value = value; toSelect.append(option); });
    toSelect.value = link.to_anchor || 'AUTO'; toLabel.htmlFor = toSelect.id;
    const saveAnchors = element('button', 'Save arrow placement'); saveAnchors.type = 'submit';
    anchorForm.append(fromLabel, fromSelect, toLabel, toSelect, saveAnchors);
    anchorForm.onsubmit = async event => {
      event.preventDefault(); saveAnchors.disabled = true;
      try {
        await api(`/links/${link.id}/anchors`, {fromAnchor: fromSelect.value, toAnchor: toSelect.value});
        $('evidence-dialog').close(); await reload();
        const updated = state.links.find(item => item.id === link.id); if (updated) showEvidence(updated);
        notice('Arrow placement saved.');
      } catch (error) { saveAnchors.disabled = false; notice(error.message, true); }
    };
    content.append(anchorForm);
    if (!link.to_collection_id && !link.from_collection_id) content.append(sharingButton('LINK', link.id, 'Connection'));
    const remove = element('button', 'Delete connection');
    remove.onclick = async () => {
      if (!window.confirm(`Delete ${connectionSourceName(link)} → ${link.relation} → ${connectionTargetName(link)}? The entities and other connections will remain.`)) return;
      remove.disabled = true;
      try {
        await api(`/links/${link.id}/remove`, {});
        $('evidence-dialog').close(); await reload(); notice('Connection deleted.');
      } catch (error) { remove.disabled = false; notice(error.message, true); }
    };
    content.append(remove);
  }
  content.append(element('p', 'Saved: ' + new Date(link.created_at).toLocaleString(), 'caption')); $('evidence-dialog').showModal();
}
function renderFields() {
  $('field-list').replaceChildren();
  if (!state.fields.length) $('field-list').append(element('p', 'No fields yet. Try “Helpfulness” as a 1–5 score, or “Traits” with your own choices.', 'muted'));
  state.fields.forEach(field => {
    const row = element('div', undefined, 'field-item'); row.append(element('strong', field.name));
    row.append(element('span', field.type === 'NUMBER' ? `Score from ${field.min_value} to ${field.max_value}` : `${field.type}${field.choices.length ? ': ' + field.choices.join(', ') : ''}`, 'muted')); if (field.can_manage) row.append(sharingButton('FIELD', field.id, field.name)); $('field-list').append(row);
  });
}
$('field-type').onchange = () => {
  $('range-fields').hidden = $('field-type').value !== 'NUMBER';
  $('choice-fields').hidden = !['SELECT', 'TAGS'].includes($('field-type').value);
};
async function renderDetail() {
  const version = ++detailVersion; const entityId = selectedId;
  const entity = state.entities.find(item => item.id === entityId);
  $('entity-detail').hidden = !entity;
  if (!entity) return;
  renderEntityCollections(entityId);
  $('photo-file').value = '';
  $('photo-form').hidden = !entity.can_edit;
  $('edit-entity').hidden = !entity.can_edit;
  $('share-entity').hidden = !entity.can_manage;
  $('entity-access').textContent = entity.can_manage ? 'Created by you' : entity.can_edit ? 'Shared · Edit access' : 'Shared · Read only';
  $('detail-photo').hidden = !entity.photo_version;
  if (entity.photo_version) {
    $('detail-photo').src = photoUrl(entity);
    $('detail-photo').alt = entity.name;
  } else $('detail-photo').removeAttribute('src');
  $('detail-roles').replaceChildren(...(entity.roles || []).map(role => element('span', role, 'pill')));
  $('detail-title').textContent = entity.name; $('detail-description').textContent = entity.description;
  $('detail-url').textContent = entity.url; $('detail-url').hidden = !entity.url;
  if (entity.url) $('detail-url').href = entity.url; else $('detail-url').removeAttribute('href');
  const fields = $('assessment-fields'); fields.replaceChildren();
  if (!state.fields.length) fields.append(element('p', 'Create assessment fields to add scores. You can save notes now.', 'muted'));
  state.fields.forEach(field => {
    const wrapper = element('div'); const label = element('label', field.name); label.htmlFor = 'assessment-' + field.id; wrapper.append(label);
    let input;
    if (field.type === 'TAGS') {
      input = element('div', undefined, 'tag-options'); input.dataset.field = field.id;
      field.choices.forEach(choice => {const option = element('label'); const checkbox = document.createElement('input'); checkbox.type = 'checkbox'; checkbox.value = choice; option.append(checkbox, document.createTextNode(choice)); input.append(option);});
    } else if (['SELECT', 'BOOLEAN'].includes(field.type)) {
      input = document.createElement('select'); input.add(new Option('Not rated', ''));
      (field.type === 'BOOLEAN' ? ['Yes', 'No'] : field.choices).forEach(choice => input.add(new Option(choice, choice)));
    } else {
      input = document.createElement('input'); input.type = field.type === 'NUMBER' ? 'number' : 'text';
      if (field.type === 'NUMBER') {input.min = field.min_value; input.max = field.max_value; input.step = 'any';} else input.maxLength = 4000;
      input.placeholder = 'Not rated';
    }
    input.id = 'assessment-' + field.id; wrapper.append(input); fields.append(wrapper);
  });
  $('assessment-notes').value = ''; $('history').textContent = 'Loading history…';
  const [history, photos] = await Promise.all([api(`/entities/${entityId}/assessments`), api(`/entities/${entityId}/photos`)]);
  if (version !== detailVersion || selectedId !== entityId) return;
  renderGallery(entityId, photos);
  $('history').replaceChildren();
  if (!history.length) $('history').append(element('p', 'No assessments yet.', 'muted'));
  history.forEach(assessment => {
    const row = element('div', undefined, 'history-item'); row.append(element('small', new Date(assessment.created_at).toLocaleString(), 'muted'));
    const values = element('dl'); Object.entries(assessment.values).forEach(([id, value]) => {values.append(element('dt', state.fields.find(field => field.id === id)?.name || id), element('dd', Array.isArray(value) ? value.join(', ') : typeof value === 'boolean' ? (value ? 'Yes' : 'No') : String(value)));});
    row.append(values, element('p', assessment.notes, 'preserve'));
    if (assessment.can_manage) row.append(sharingButton('ASSESSMENT', assessment.id, 'Assessment')); $('history').append(row);
  });
}
function renderSuggestions() {
  $('suggestion-list').replaceChildren();
  const pending = state.suggestions.filter(suggestion => suggestion.status === 'PENDING');
  if (!pending.length) $('suggestion-list').append(element('div', 'No suggestions awaiting review. Open AI extraction to run another source or check the extraction result.', 'panel muted'));
  pending.forEach(suggestion => {
    const panel = element('section', undefined, 'suggestion'); panel.append(element('span', 'UNREVIEWED AI SUGGESTION', 'eyebrow'), element('h2', `${suggestion.from_name} → ${suggestion.relation} → ${suggestion.to_name}`), element('blockquote', suggestion.evidence));
    panel.append(element('p', `When: ${suggestion.occurred || 'Not specified'} · ${suggestion.source_url || 'Pasted text'}`, 'caption'));
    const controls = element('div', undefined, 'form-grid');
    const subjectPicker = createIdentityPicker('Subject identity', suggestion.from_name);
    const objectPicker = createIdentityPicker('Object identity', suggestion.to_name);
    const from = subjectPicker.select, to = objectPicker.select;
    controls.append(subjectPicker.wrapper, objectPicker.wrapper); panel.append(controls);
    const actions = element('div', undefined, 'actions'); const accept = element('button', 'Accept connection', 'primary'), reject = element('button', 'Reject');
    async function review(action) {
      if (action === 'accept' && (!from.value || !to.value)) return notice('Select both identities before accepting.', true);
      accept.disabled = true; reject.disabled = true;
      try {await api(`/suggestions/${suggestion.id}/review`, {action, fromId: from.value.startsWith('NEW:') ? '' : from.value, toId: to.value.startsWith('NEW:') ? '' : to.value, fromType: from.value.startsWith('NEW:') ? from.value.slice(4) : null, toType: to.value.startsWith('NEW:') ? to.value.slice(4) : null}); await reload(); notice(action === 'accept' ? 'Connection accepted and saved.' : 'Suggestion rejected.');}
      catch (error) {notice(error.message, true); accept.disabled = false; reject.disabled = false;}
    }
    accept.disabled = !suggestion.can_edit; reject.disabled = !suggestion.can_edit;
    if (suggestion.can_manage) actions.append(sharingButton('SUGGESTION', suggestion.id, 'AI suggestion'));
    accept.onclick = () => review('accept'); reject.onclick = () => review('reject'); actions.append(accept, reject); panel.append(actions); $('suggestion-list').append(panel);
  });
}
function photoUrl(entity) {
  return `/api/entities/${encodeURIComponent(entity.id)}/photo?v=${encodeURIComponent(entity.photo_version)}`;
}
async function uploadPhoto(entityId, file) {
  if (!['image/jpeg', 'image/png'].includes(file.type)) throw new Error('Choose a JPEG or PNG photo.');
  if (file.size > 5 * 1024 * 1024) throw new Error('Original photo must be at most 5 MB.');
  let bitmap;
  try { bitmap = await createImageBitmap(file); } catch (error) { throw new Error('Unable to read that image.'); }
  try {
    const canvas = document.createElement('canvas');
    const scale = Math.min(1, 1024 / Math.max(bitmap.width, bitmap.height));
    canvas.width = Math.max(1, Math.round(bitmap.width * scale));
    canvas.height = Math.max(1, Math.round(bitmap.height * scale));
    const context = canvas.getContext('2d');
    context.fillStyle = '#ffffff'; context.fillRect(0, 0, canvas.width, canvas.height);
    context.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', .8));
    if (!blob || blob.size > 512 * 1024) throw new Error('Photo is still too large after resizing. Choose a smaller image.');
    const bytes = new Uint8Array(await blob.arrayBuffer());
    let binary = '';
    for (let offset = 0; offset < bytes.length; offset += 8192) binary += String.fromCharCode(...bytes.subarray(offset, offset + 8192));
    return await api(`/entities/${entityId}/photos`, {data: btoa(binary)});
  } finally { bitmap.close(); }
}
async function uploadPhotos(entityId, files) {
  let saved = 0;
  const errors = [];
  for (const file of files) {
    try { await uploadPhoto(entityId, file); saved++; }
    catch (error) { errors.push(`${file.name}: ${error.message}`); }
  }
  return {saved, errors};
}
function renderGallery(entityId, photos) {
  $('photo-gallery').replaceChildren();
  photos.forEach(photo => {
    const tile = element('section', undefined, 'photo-tile');
    const image = element('img');
    const url = `/api/entities/${entityId}/photos/${photo.id}`;
    image.src = url; image.alt = nameOf(entityId); image.loading = 'lazy';
    const link = element('a'); link.href = url; link.target = '_blank'; link.rel = 'noopener noreferrer'; link.append(image); tile.append(link);
    const actions = element('div', undefined, 'actions');
    const cover = element('button', photo.is_cover ? 'Cover photo' : 'Use as cover'); cover.disabled = photo.is_cover;
    const remove = element('button', 'Remove');
    async function change(action) {
      cover.disabled = true; remove.disabled = true;
      try { await api(`/entities/${entityId}/photos/${photo.id}/${action}`, {}); await reload(); notice(action === 'cover' ? 'Cover photo updated.' : 'Photo removed.'); }
      catch (error) { cover.disabled = photo.is_cover; remove.disabled = false; notice(error.message, true); }
    }
    cover.onclick = () => change('cover'); remove.onclick = () => change('remove'); if (state.entities.find(item => item.id === entityId)?.can_edit) { actions.append(cover, remove); tile.append(actions); } $('photo-gallery').append(tile);
  });
}
bindForm('photo-form', async () => {
  const files = [...$('photo-file').files];
  const entityId = selectedId;
  if (!files.length || !entityId) return;
  notice(`Uploading ${files.length} photos…`);
  const result = await uploadPhotos(entityId, files);
  await reload();
  notice(`${result.saved} photos added.` + (result.errors.length ? ' Failed: ' + result.errors.join('; ') : ''), !!result.errors.length);
});
bindForm('entity-form', async () => {
  const mapOrderInput = $('entity-map-order').value.trim();
  const mapLevelInput = $('entity-map-level').value.trim();
  const mapLabels = [...$('entity-map-label-list').querySelectorAll('input')].map(input => input.value.trim()).filter(Boolean);
  const collectionIds = editingEntityId ? [] : [...$('entity-create-collection-options').querySelectorAll('input:checked')].map(input => input.value);
  const entity = await api(editingEntityId ? `/entities/${editingEntityId}/edit` : '/entities', {name: $('entity-name').value, type: $('entity-type').value, description: $('entity-description').value, url: $('entity-url').value, roles: $('entity-roles').value.split(',').map(role => role.trim()).filter(Boolean), mapOrder: mapOrderInput ? Number(mapOrderInput) : null, mapLevel: mapLevelInput ? Number(mapLevelInput) : null, mapLabels, collectionIds});
  selectedId = entity.id;
  if (!editingEntityId) $('explore-collection').value = '';
  const files = [...$('entity-photo').files];
  let photoError = null;
  if (files.length) {
    const result = await uploadPhotos(entity.id, files);
    photoError = result.errors.length ? `${result.saved} uploaded; ${result.errors.join('; ')}` : null;
  }
  editingEntityId = null; $('entity-dialog').close(); $('entity-form').reset(); await reload();
  notice(photoError ? `Entity saved, but photo upload failed: ${photoError}. Upload it from entity details.` : 'Entity saved.', !!photoError);
});
bindForm('link-form', async () => {
  await api('/links', {fromId: $('link-source-type').value === 'ENTITY' ? $('link-from').value : '', fromCollectionId: $('link-source-type').value === 'COLLECTION' ? $('link-from-whole-collection').value : '', toId: $('link-target-type').value === 'ENTITY' ? $('link-to').value : '', toCollectionId: $('link-target-type').value === 'COLLECTION' ? $('link-to').value : '', relation: $('link-relation').value, sourceUrl: $('link-source').value, evidence: $('link-evidence').value, occurred: $('link-date').value, fromAnchor: $('link-from-anchor').value, toAnchor: $('link-to-anchor').value});
  $('link-dialog').close(); $('link-form').reset(); await reload(); notice('Connection saved with its evidence.');
});
bindForm('field-form', async () => {
  await api('/fields', {name: $('field-name').value, type: $('field-type').value, min: Number($('field-min').value), max: Number($('field-max').value), choices: $('field-choices').value.split('\n').map(value => value.trim()).filter(Boolean)});
  $('field-name').value = ''; await reload(); notice('Assessment field created.');
});
bindForm('assessment-form', async () => {
  const entityId = selectedId; if (!entityId) return;
  const values = {};
  state.fields.forEach(field => {
    const input = $('assessment-' + field.id);
    if (field.type === 'TAGS') {const tags = [...input.querySelectorAll('input:checked')].map(item => item.value); if (tags.length) values[field.id] = tags;}
    else if (input.value !== '') values[field.id] = field.type === 'NUMBER' ? Number(input.value) : field.type === 'BOOLEAN' ? input.value === 'Yes' : input.value;
  });
  await api(`/entities/${entityId}/assessments`, {values, notes: $('assessment-notes').value});
  await renderDetail(); notice('Private assessment saved. Earlier assessments remain in history.');
});
bindForm('extract-form', async () => {
  const status = $('extract-status');
  const started = Date.now();
  let suggestions = null;
  status.hidden = false;
  status.className = 'caption';
  status.textContent = 'Waiting for Ollama… Each attempt can take up to two minutes, with one recheck.';
  $('extract-form').setAttribute('aria-busy', 'true');
  $('extract-button').textContent = 'Extracting…';
  status.scrollIntoView({block: 'nearest'});
  const timer = setInterval(() => {
    const elapsed = Math.floor((Date.now() - started) / 1000);
    status.textContent = `Waiting for Ollama… ${elapsed}s elapsed. Each attempt can take up to two minutes, with one recheck.`;
  }, 1000);
  try {
    suggestions = await api('/extract', {text: $('source-text').value, sourceUrl: $('source-url').value});
    clearInterval(timer);
    if (!suggestions.length) {
      status.textContent = 'Ollama returned no relationships after a recheck. No suggestions were saved. Your source text is still here; this does not prove that the source has no relationships.';
      notice(status.textContent);
      return;
    }
    status.textContent = `${suggestions.length} suggestions saved. Opening Review suggestions…`;
    await reload();
    switchTab('review');
    $('review').scrollIntoView({block: 'start'});
    notice(`${suggestions.length} suggestions saved for review. Select identities and accept a suggestion to add its connection.`);
  } catch (error) {
    clearInterval(timer);
    status.className = 'error';
    status.textContent = suggestions?.length
      ? `${suggestions.length} suggestions were saved, but the view could not refresh: ${error.message}. Refresh the page and open Review suggestions.`
      : `Extraction failed: ${error.message}. Your source text has been kept.`;
    throw error;
  } finally {
    clearInterval(timer);
    $('extract-form').setAttribute('aria-busy', 'false');
    $('extract-button').textContent = 'Extract suggestions';
  }
});
bindForm('crawl-form', async () => {
  $('crawl-button').textContent = 'Fetching and extracting…';
  $('crawl-results').replaceChildren(element('p', 'Processing bounded public pages. Each AI attempt can take up to two minutes, with one recheck for empty or malformed output. Completed suggestions remain in Review suggestions even if you leave this screen.', 'muted'));
  try {
    const result = await api('/crawl', {url: $('crawl-url').value, maxPages: Number($('crawl-pages').value), maxDepth: Number($('crawl-depth').value)});
    $('crawl-results').replaceChildren();
    result.pages.forEach(page => {
      const row = element('div', undefined, 'field-item');
      const link = element('a', page.title || page.url); link.href = page.url; link.target = '_blank'; link.rel = 'noopener noreferrer';
      row.append(link, element('p', page.status + (page.suggestions === undefined ? '' : ` · ${page.suggestions} suggestions`) + (page.textTruncated ? ' · First 24,000 characters analyzed' : ''), 'caption'));
      $('crawl-results').append(row);
    });
    if (result.limitReached) $('crawl-results').append(element('p', 'The page limit was reached. More links remain; import a selected page to explore further.', 'caption'));
    const review = element('button', `Review ${result.suggestions.length} relationship suggestions`);
    review.onclick = () => switchTab('review'); $('crawl-results').append(review);
    await reload(); notice(`${result.suggestions.length} private suggestions saved. Review identities and evidence before accepting.`);
  } catch (error) {
    $('crawl-results').replaceChildren(element('p', error.message, 'error'));
    throw error;
  } finally { $('crawl-button').textContent = 'Fetch pages and extract suggestions'; }
});
async function checkOllama() {
  try {const result = await api('/ollama'); $('ollama-status').textContent = result.available ? `Server reachable. Configured model: ${result.model}. Model availability is checked during extraction.` : `Server unavailable. Start Ollama and install ${result.model}, or update OLLAMA_MODEL.`;}
  catch (error) {$('ollama-status').textContent = error.message;}
}
$('check-ollama').onclick = checkOllama;


function sharingButton(type, id, name) {
  const button = element('button', 'Sharing'); button.type = 'button';
  button.onclick = () => openSharing(type, id, name).catch(error => notice(error.message, true));
  return button;
}
function openEntityEditor(entityId) {
  const entity = state.entities.find(item => item.id === entityId);
  if (!entity?.can_edit) return;
  editingEntityId = entity.id; $('entity-form').reset();
  $('entity-name').value = entity.name; $('entity-type').value = entity.type;
  $('entity-description').value = entity.description; $('entity-url').value = entity.url;
  $('entity-roles').value = (entity.roles || []).join(', ');
  $('entity-map-order').value = entity.map_order ?? '';
  $('entity-map-level').value = entity.map_level ?? '';
  renderMapLabelInputs(entity.map_labels || (entity.map_label ? [entity.map_label] : []));
  $('entity-form').querySelector('h2').textContent = 'Edit entity';
  $('entity-form').querySelector('[type=submit]').textContent = 'Save changes';
  $('entity-create-collections').hidden = true;
  $('entity-dialog').showModal();
}
$('edit-entity').onclick = () => openEntityEditor(selectedId);
$('share-entity').onclick = () => openSharing('ENTITY', selectedId, nameOf(selectedId)).catch(error => notice(error.message, true));
async function reloadGroups() {
  groups = await api('/groups'); $('group-list').replaceChildren();
  if (!groups.length) $('group-list').append(element('p', 'No groups yet.', 'muted'));
  groups.forEach(group => {
    const row = element('div', undefined, 'field-item'); row.append(element('strong', group.name));
    row.append(element('span', group.can_manage ? 'You manage this group' : 'You are a member', 'caption'));
    if (group.can_manage) {
      const manage = element('button', 'Manage members');
      manage.onclick = () => showMembers(group.id).catch(error => notice(error.message, true)); row.append(manage);
    }
    $('group-list').append(row);
  });
}
async function showMembers(id) {
  selectedGroupId = id; const members = await api(`/groups/${id}/members`);
  $('group-detail').hidden = false; $('group-title').textContent = groups.find(group => group.id === id)?.name || 'Group';
  $('member-list').replaceChildren(element('p', 'You manage this group and retain access as its owner.', 'caption'));
  members.forEach(member => {
    const row = element('div', undefined, 'field-item'); row.append(element('span', member.member_subject));
    const remove = element('button', 'Remove');
    remove.onclick = async () => {
      try { await api(`/groups/${id}/members/${member.member_key}/remove`, {}); await showMembers(id); await reload(); notice('Membership removed. Group access has been revoked.'); }
      catch (error) { notice(error.message, true); }
    };
    row.append(remove); $('member-list').append(row);
  });
}
bindForm('group-form', async () => {
  const group = await api('/groups', {name: $('group-name').value}); $('group-form').reset();
  await reloadGroups(); await showMembers(group.id); notice('Group created.');
});
bindForm('member-form', async () => {
  await api(`/groups/${selectedGroupId}/members`, {subject: $('member-subject').value});
  $('member-form').reset(); await showMembers(selectedGroupId); notice('Member added.');
});
async function openSharing(type, id, name) {
  sharingRecord = {type, id};
  $('sharing-title').textContent = 'Sharing · ' + name;
  await reloadGroups();
  $('grantee-group').replaceChildren(...groups.map(group => new Option(group.name, group.id)));
  $('sharing-form').reset(); updateGrantee(); await renderGrants();
  if (!$('sharing-dialog').open) $('sharing-dialog').showModal();
}
async function renderGrants() {
  const {type, id} = sharingRecord; const grants = await api(`/shares/${type}/${id}`);
  $('grant-list').replaceChildren();
  if (!grants.length) $('grant-list').append(element('p', 'Private · only you can access this record.', 'muted'));
  grants.forEach(grant => {
    const row = element('div', undefined, 'field-item');
    row.append(element('span', `${grant.grantee_label} · ${grant.grantee_type} · ${grant.permission}`));
    const revoke = element('button', 'Revoke');
    revoke.onclick = async () => {
      try { await api(`/shares/${type}/${id}/${grant.id}/remove`, {}); await renderGrants(); await reload(); notice('Access revoked. Other grants or group memberships may still provide access.'); }
      catch (error) { notice(error.message, true); }
    };
    row.append(revoke); $('grant-list').append(row);
  });
}
function updateGrantee() {
  const kind = $('grantee-type').value;
  $('grantee-user').hidden = $('grantee-user-label').hidden = kind !== 'USER';
  $('grantee-user').required = kind === 'USER';
  $('grantee-group').hidden = $('grantee-group-label').hidden = kind !== 'GROUP';
  $('grantee-group').required = kind === 'GROUP';
  // Edit applies to entity metadata/photos and suggestion review; other records are immutable.
  const editAllowed = kind !== 'ALL' && ['ENTITY', 'SUGGESTION'].includes(sharingRecord?.type);
  $('grant-permission').querySelector('[value=EDIT]').disabled = !editAllowed;
  if (!editAllowed) $('grant-permission').value = 'READ';
}
$('grantee-type').onchange = updateGrantee;
bindForm('sharing-form', async () => {
  const {type, id} = sharingRecord;
  await api(`/shares/${type}/${id}`, {granteeType: $('grantee-type').value,
    grantee: $('grantee-type').value === 'GROUP' ? $('grantee-group').value : $('grantee-user').value,
    permission: $('grant-permission').value});
  await renderGrants(); notice('Access saved. Shared connections also require access to both entities.');
});

function entitiesForCollection(collectionId) {
  if (!collectionId) return state.entities;
  const collection = collections.find(item => item.id === collectionId);
  const members = new Set(collection?.entity_ids || []);
  return state.entities.filter(entity => members.has(entity.id));
}
function fillCollectionSelect(select) {
  const previous = select.value;
  select.replaceChildren(new Option('All entities', ''));
  collections.forEach(collection => select.add(new Option(collection.name, collection.id)));
  select.value = collections.some(collection => collection.id === previous) ? previous : '';
}
function createIdentityPicker(label, name) {
  const wrapper = element('div');
  const filterLabel = element('label', 'Existing entities in collection');
  const filter = element('select'); fillCollectionSelect(filter); filterLabel.append(filter);
  const identityLabel = element('label', label);
  const select = element('select');
  function update() {
    const previous = select.value;
    fillEntitySelect(select, `Identity for ${name}`, filter.value);
    ['PERSON', 'ORGANIZATION', 'PLACE', 'EVENT', 'PROFILE', 'DOCUMENT', 'OTHER'].forEach(type => {
      select.add(new Option(`Create new ${type.toLowerCase()} from this name`, 'NEW:' + type));
    });
    if (previous?.startsWith('NEW:')) select.value = previous;
  }
  filter.onchange = update; update(); identityLabel.append(select);
  wrapper.append(filterLabel, identityLabel);
  return {wrapper, select};
}
function updateConnectionTarget() {
  const isCollection = $('link-target-type').value === 'COLLECTION';
  $('link-to-collection').hidden = $('link-to-collection-label').hidden = isCollection;
  $('link-to-label').textContent = isCollection ? 'To collection' : 'To entity';
  if (isCollection) {
    const previous = $('link-to').value;
    const empty = new Option('Select collection', ''); empty.disabled = true; empty.selected = true;
    $('link-to').replaceChildren(empty);
    collections.forEach(item => $('link-to').add(new Option(`${item.name} · ${item.entity_ids.length} members`, item.id)));
    if (collections.some(item => item.id === previous)) $('link-to').value = previous;
  } else fillEntitySelect($('link-to'), 'Select object', $('link-to-collection').value);
  previewCollectionTarget();
}
function updateConnectionSource() {
  const isCollection = $('link-source-type').value === 'COLLECTION';
  $('link-from-filter-label').hidden = $('link-from-collection-filter').hidden = isCollection;
  $('link-from-label').hidden = $('link-from').hidden = isCollection;
  $('link-from').required = !isCollection;
  $('link-from-whole-collection-label').hidden = $('link-from-whole-collection').hidden = !isCollection;
  $('link-from-whole-collection').required = isCollection;
  $('link-source-preview').hidden = !isCollection;
  previewCollectionSource();
}
function openMapConnection(source, target) {
  $('link-source-type').value = source.type;
  $('link-from-collection-filter').value = '';
  fillEntitySelect($('link-from'), 'Select subject', '');
  $('link-from-whole-collection').value = '';
  if (source.type === 'COLLECTION') $('link-from-whole-collection').value = source.id;
  else $('link-from').value = source.id;
  updateConnectionSource();

  $('link-target-type').value = target.type;
  $('link-to-collection').value = '';
  updateConnectionTarget();
  $('link-to').value = target.id;
  $('link-relation').value = '';
  $('link-source').value = '';
  $('link-evidence').value = '';
  $('link-date').value = '';
  $('link-dialog').showModal();
}
function previewCollectionSource() {
  const preview = $('link-source-preview');
  const source = collections.find(item => item.id === $('link-from-whole-collection').value);
  preview.textContent = source
    ? `Current members: ${source.entity_ids.map(nameOf).join(', ') || 'None'}. The connection starts from the collection and follows its membership.`
    : 'Choose a collection to use as the connection source.';
}
function previewCollectionTarget() {
  const preview = $('link-target-preview');
  preview.hidden = $('link-target-type').value !== 'COLLECTION';
  const target = collections.find(item => item.id === $('link-to').value);
  preview.textContent = target
    ? `Current members: ${target.entity_ids.map(nameOf).join(', ') || 'None'}. One connection to the collection; it follows membership changes and remains private to you.`
    : 'Choose a collection to review its current members.';
}
function renderCollections() {
  ['explore-collection', 'link-from-collection-filter', 'link-from-whole-collection', 'link-to-collection'].forEach(id => fillCollectionSelect($(id)));
  $('collection-list').replaceChildren();
  if (!collections.length) $('collection-list').append(element('p', 'No collections yet. Create your first collection here.', 'muted'));
  collections.forEach(collection => {
    const row = element('div', undefined, 'field-item');
    row.append(element('strong', collection.name), element('span', `${collection.entity_ids.length} entities you can access`, 'caption'));
    const levelForm = element('form', undefined, 'collection-level-form');
    const label = element('label', 'Map level · lower numbers are outer');
    const input = element('input'); input.type = 'number'; input.min = -100; input.max = 100; input.step = 1;
    input.placeholder = 'Automatic'; input.value = collection.map_level ?? ''; label.append(input);
    const save = element('button', 'Save level'); save.type = 'submit';
    levelForm.append(label, save);
    levelForm.onsubmit = async event => {
      event.preventDefault(); save.disabled = true;
      try {
        await api(`/collections/${collection.id}/level`, {level: input.value === '' ? null : Number(input.value)});
        await reload(); notice('Map level saved. Lower-level collections wrap higher-level collections when membership allows.');
      } catch (error) { notice(error.message, true); } finally { save.disabled = false; }
    };
    row.append(levelForm);
    const orderForm = element('form', undefined, 'collection-level-form');
    const orderLabel = element('label', 'Left-to-right order · lower numbers appear farther left');
    const orderInput = element('input'); orderInput.type = 'number'; orderInput.min = -100; orderInput.max = 100; orderInput.step = 1;
    orderInput.placeholder = 'Automatic'; orderInput.value = collection.map_order ?? ''; orderLabel.append(orderInput);
    const saveOrder = element('button', 'Save order'); saveOrder.type = 'submit';
    orderForm.append(orderLabel, saveOrder);
    orderForm.onsubmit = async event => {
      event.preventDefault(); saveOrder.disabled = true;
      try {
        await api(`/collections/${collection.id}/order`, {order: orderInput.value === '' ? null : Number(orderInput.value)});
        await reload(); notice('Collection order saved. Lower numbers appear farther left.');
      } catch (error) { notice(error.message, true); } finally { saveOrder.disabled = false; }
    };
    row.append(orderForm);
    const actions = element('div', undefined, 'actions');
    const view = element('button', 'View entities');
    view.onclick = () => {
      $('explore-collection').value = collection.id; switchTab('explore');
      applyExploreCollection(); $('explore').scrollIntoView({block: 'start'});
    };
    const rename = element('button', 'Rename');
    rename.onclick = async () => {
      const name = window.prompt('Collection name', collection.name); if (name === null) return;
      try { await api(`/collections/${collection.id}/rename`, {name}); await reload(); notice('Collection renamed.'); }
      catch (error) { notice(error.message, true); }
    };
    const remove = element('button', 'Delete collection');
    remove.onclick = async () => {
      if (!window.confirm(`Delete the collection “${collection.name}”? Its entities and connections will remain.`)) return;
      try { await api(`/collections/${collection.id}/remove`, {}); await reload(); notice('Collection deleted. Entities and connections were kept.'); }
      catch (error) { notice(error.message, true); }
    };
    actions.append(view, rename, remove); row.append(actions); $('collection-list').append(row);
  });
}
function renderEntityCollections(entityId) {
  const options = $('entity-collection-options'); options.replaceChildren();
  if (!collections.length) options.append(element('p', 'Create collections in the Collections tab, then add this entity here.', 'caption'));
  collections.forEach(collection => {
    const label = element('label'); const checkbox = element('input');
    checkbox.type = 'checkbox'; checkbox.value = collection.id;
    checkbox.checked = collection.entity_ids.includes(entityId);
    label.append(checkbox, document.createTextNode(collection.name)); options.append(label);
  });
}
async function applyExploreCollection() {
  $('graph').scrollTop = 0;
  if (!entitiesForCollection($('explore-collection').value).some(entity => entity.id === selectedId)) selectedId = null;
  renderEntities(); renderGraph();
  try { await renderDetail(); } catch (error) { notice(error.message, true); }
}
$('explore-collection').onchange = applyExploreCollection;
$('link-from-collection-filter').onchange = () => fillEntitySelect($('link-from'), 'Select subject', $('link-from-collection-filter').value);
$('link-source-type').onchange = updateConnectionSource;
$('link-from-whole-collection').onchange = previewCollectionSource;
$('link-to-collection').onchange = updateConnectionTarget;
$('link-target-type').onchange = () => { $('link-to').value = ''; updateConnectionTarget(); };
$('link-to').onchange = previewCollectionTarget;
bindForm('collection-form', async () => {
  await api('/collections', {name: $('collection-name').value}); $('collection-form').reset();
  await reload(); notice('Collection created. Select an entity in Explore to add it.');
});
bindForm('entity-collections-form', async () => {
  const entityId = selectedId; if (!entityId) return;
  const selected = new Set([...$('entity-collection-options').querySelectorAll('input:checked')].map(input => input.value));
  try {
    for (const collection of collections) {
      const wasMember = collection.entity_ids.includes(entityId);
      const isMember = selected.has(collection.id);
      if (wasMember !== isMember) await api(`/collections/${collection.id}/entities/${entityId}${isMember ? '' : '/remove'}`, {});
    }
  } catch (error) {
    await reload(); throw new Error(`Some collection changes may have been saved. ${error.message}`);
  }
  await reload(); notice('Collections updated. Sharing permissions are unchanged.');
});
reload().catch(error => notice(error.message, true)); checkOllama();
