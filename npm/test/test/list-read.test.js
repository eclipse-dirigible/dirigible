import assert from 'node:assert/strict';
import { test } from 'node:test';
import { isListRead } from '../src/list-read.js';

const CONTROLLER = '/services/java/shop/gen/shop/api/Settings/CountryController';
const request = (method, path) => ({ method: () => method, url: () => 'http://localhost:8080' + path });

test('a paged list reads its rows with POST <controller>/search (dirigible #9273)', () => {
  assert.equal(isListRead(request('POST', CONTROLLER + '/search'), CONTROLLER), true);
  assert.equal(isListRead(request('POST', CONTROLLER + '/search?mine=true'), CONTROLLER), true);
});

test('a tree, a calendar or a list of an older template reads with GET <controller>', () => {
  assert.equal(isListRead(request('GET', CONTROLLER), CONTROLLER), true);
  assert.equal(isListRead(request('GET', CONTROLLER + '?$limit=20&$offset=0'), CONTROLLER), true);
});

test('the count, a single record and another controller are not the list read', () => {
  assert.equal(isListRead(request('POST', CONTROLLER + '/count'), CONTROLLER), false);
  assert.equal(isListRead(request('GET', CONTROLLER + '/count'), CONTROLLER), false);
  assert.equal(isListRead(request('GET', CONTROLLER + '/7'), CONTROLLER), false);
  assert.equal(isListRead(request('POST', CONTROLLER), CONTROLLER), false);
  assert.equal(isListRead(request('POST', '/services/java/shop/gen/shop/api/Settings/CurrencyController/search'), CONTROLLER), false);
});
