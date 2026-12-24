// Whether a browser request is a generated list's own read of its rows from the entity controller at
// `controllerPath`. A paged list reads its page with POST <controller>/search since dirigible #9273 (its
// total comes from POST <controller>/count, which carries no rows); a tree, a calendar and a list of an
// older template read with GET <controller> (dirigible #9310).
export function isListRead(request, controllerPath) {
  const method = request.method();
  const { pathname } = new URL(request.url());
  return (method === 'GET' && pathname === controllerPath) || (method === 'POST' && pathname === controllerPath + '/search');
}
