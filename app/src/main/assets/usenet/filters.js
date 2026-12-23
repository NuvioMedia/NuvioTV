// Edits the same ordered lists as the TV. The native evaluator handles previews and live results.
let filterDraft;
let filtersChanged = false;

function filterElement(tag, text) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  return node;
}

function filterChanged() {
  filtersChanged = true;
  $('rankingDirty').textContent = rankingText.draft;
  $('rankingResults').replaceChildren();
}

function filterCheckbox(parent, label, checked, change) {
  const row = filterElement('label');
  row.className = 'check';
  const box = filterElement('input');
  box.type = 'checkbox';
  box.checked = checked;
  box.onchange = () => { change(box.checked); filterChanged(); };
  row.append(box, document.createTextNode(label));
  parent.append(row);
}

function orderedFilterList(parent, values, label, change) {
  parent.replaceChildren();
  function move(index, target) {
    const next = values.slice();
    const [value] = next.splice(index, 1);
    if (target >= 0) next.splice(target, 0, value);
    change(next);
    filterChanged();
  }
  let dragged;
  values.forEach((value, i) => {
    const row = filterElement('div');
    row.className = 'ranking-card';
    row.draggable = true;
    row.ondragstart = event => { dragged = i; event.dataTransfer.setData('text/plain', String(i)); };
    row.ondragend = () => { dragged = undefined; };
    row.ondragover = event => { if (dragged !== undefined) event.preventDefault(); };
    row.ondrop = event => { if (dragged !== undefined) { event.preventDefault(); move(dragged, i); } };
    row.append(filterElement('b', (i + 1) + '. ' + label(value)));
    const controls = filterElement('div');
    controls.className = 'ranking-controls';
    for (const [text, target, disabled] of [[rankingText.up, i - 1, i === 0],
      [rankingText.down, i + 1, i === values.length - 1], [rankingText.remove, -1, false]]) {
      const button = filterElement('button', text);
      button.type = 'button';
      button.disabled = disabled;
      button.setAttribute('aria-label', text + ' · ' + label(value));
      button.onclick = () => move(i, target);
      controls.append(button);
    }
    row.append(controls);
    parent.append(row);
  });
}

function renderFilterCategory() {
  const key = $('filtersCategory').value;
  const category = rankingState.criteria.find(item => item.key === key);
  const rules = filterDraft.categories[key];
  const fields = $('filtersFields');
  const previouslyOpen = new Set(Array.from(fields.querySelectorAll('details[open]'), node => node.dataset.field));
  fields.replaceChildren();
  const label = value => category.choices.find(option => option.value === value)?.title || value;
  for (const [field, title, hint] of filterText.fields) {
    const picker = filterElement('details');
    picker.dataset.field = field;
    picker.className = 'ranking-card';
    picker.open = previouslyOpen.has(field);
    const summary = filterElement('summary');
    function updateSummary() {
      summary.replaceChildren(document.createTextNode(title));
      for (const value of rules[field]) summary.append(filterElement('span', label(value)));
    }
    updateSummary();
    picker.append(summary, filterElement('p', field === 'excluded' && key.endsWith('_LANGUAGE') ? filterText.languageExclude : hint));
    const choices = filterElement('div');
    choices.className = 'filter-picks';
    picker.append(choices);
    for (const option of category.choices) {
      filterCheckbox(choices, option.title, rules[field].includes(option.value), checked => {
        if (field === 'preferred' && checked && !rules.preferred.length && !filterDraft.priority.includes(key))
          filterDraft.priority.push(key);
        rules[field] = checked ? rules[field].concat(option.value) : rules[field].filter(v => v !== option.value);
        updateSummary();
        if (field === 'preferred') { renderOrder(); renderFilterPriority(); }
      });
    }
    fields.append(picker);
  }
  function renderOrder() {
    $('filterOrderTitle').hidden = !rules.preferred.length;
    orderedFilterList($('filterOrder'), rules.preferred, label, next => {
      rules.preferred = next;
      renderFilterCategory();
      renderFilterPriority();
    });
  }
  renderOrder();
}

function renderFilterPriority() {
  const order = filterDraft.priority;
  const criteria = rankingState.criteria;
  const choices = $('priorityChoices');
  const summary = filterElement('summary', filterText.select);
  choices.replaceChildren(summary);
  for (const item of criteria) {
    if (filterDraft.categories[item.key] && !filterDraft.categories[item.key].preferred.length && !order.includes(item.key)) continue;
    filterCheckbox(choices, item.name, order.includes(item.key), checked => {
      filterDraft.priority = checked ? order.concat(item.key) : order.filter(key => key !== item.key);
      renderFilterPriority();
    });
  }
  orderedFilterList($('filterPriority'), order, key => criteria.find(item => item.key === key).name, next => {
    filterDraft.priority = next;
    renderFilterPriority();
  });
  const directions = $('filterDirections');
  directions.replaceChildren();
  if (order.includes('SIZE')) filterCheckbox(directions, filterText.smallest, filterDraft.smallestFirst, v => { filterDraft.smallestFirst = v; });
  if (order.includes('AGE')) filterCheckbox(directions, filterText.oldest, filterDraft.oldestFirst, v => { filterDraft.oldestFirst = v; });
}

function loadFilterDraft() {
  filterDraft = rankingClone(rankingState.filters);
  filtersChanged = false;
  const picker = $('filtersCategory');
  const before = picker.value;
  picker.replaceChildren();
  let group;
  for (const item of rankingState.criteria.filter(item => Object.hasOwn(filterDraft.categories, item.key))) {
    const section = item.key.endsWith('_LANGUAGE') ? filterText.languages : item.key === 'INDEXER' ? filterText.source : filterText.quality;
    if (!group || group.label !== section) {
      group = filterElement('optgroup');
      group.label = section;
      picker.append(group);
    }
    const option = filterElement('option', item.name);
    option.value = item.key;
    group.append(option);
  }
  if (before && filterDraft.categories[before]) picker.value = before;
  picker.onchange = () => { $('filtersFields').replaceChildren(); renderFilterCategory(); };
  renderFilterCategory();
  renderFilterPriority();
}
