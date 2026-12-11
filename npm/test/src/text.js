// A locator's `hasText` string matches a SUBSTRING, case-insensitively - so a label that is part of
// another one ("Reason" in "Correction Reason", "Paid" in "Overpaid") matches the longer element too:
// an absence assertion then fails on a page that renders correctly, and a presence assertion passes
// on the wrong element (dirigible #9206). This is the whole-text match instead: the element's text
// is the given text and nothing else, give or take the whitespace the markup puts around and
// between its words.
export function exactText(text) {
  const words = String(text).trim().split(/\s+/).map((word) => word.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  return new RegExp('^\\s*' + words.join('\\s+') + '\\s*$');
}
