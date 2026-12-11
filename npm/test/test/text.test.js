import assert from 'node:assert/strict';
import { test } from 'node:test';
import { exactText } from '../src/text.js';

test('a label does not match a longer label that contains it', () => {
  assert.equal(exactText('Reason').test('Correction Reason'), false);
  assert.equal(exactText('Paid').test('Overpaid'), false);
  assert.equal(exactText('Notes').test('Credit Notes'), false);
  assert.equal(exactText('Correction Reason').test('Reason'), false);
});

test('a label matches its own text', () => {
  assert.equal(exactText('Reason').test('Reason'), true);
  assert.equal(exactText('Correction Reason').test('Correction Reason'), true);
});

test('the whitespace of the markup around and between the words is not part of the label', () => {
  assert.equal(exactText('Correction Reason').test('\n      Correction\n  Reason\n    '), true);
  assert.equal(exactText('  Reason ').test('Reason'), true);
  assert.equal(exactText('Correction Reason').test('CorrectionReason'), false);
});

test('the letter case is part of the label', () => {
  assert.equal(exactText('Reason').test('reason'), false);
});

test('a regular-expression character in a label is read literally', () => {
  assert.equal(exactText('Amount (net)').test('Amount (net)'), true);
  assert.equal(exactText('Amount (net)').test('Amount net'), false);
  assert.equal(exactText('Rate %').test('Rate %'), true);
  assert.equal(exactText('A.B').test('AxB'), false);
  assert.equal(exactText('Price $').test('Price $'), true);
  assert.equal(exactText('C++ [x]').test('C++ [x]'), true);
});
