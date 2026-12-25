import { isCollection, parseDocument } from 'yaml';

export type YamlPath = (string | number)[];
const print = { lineWidth: 0, flowCollectionPadding: true };

/** Sets one value and leaves comments, order and unknown sections as they are. */
export function setIn(text: string, path: YamlPath, value: unknown): string {
  const doc = parseDocument(text);
  // An empty section, "repos:" with nothing below it, is null and cannot hold a key.
  for (let i = 1; i < path.length; i++) {
    const above = path.slice(0, i);
    if (doc.hasIn(above) && !isCollection(doc.getIn(above, true))) doc.setIn(above, doc.createNode({}));
  }
  doc.setIn(path, doc.createNode(value));
  return doc.toString(print);
}

export function removeIn(text: string, path: YamlPath): string {
  const doc = parseDocument(text);
  if (!doc.hasIn(path)) return text;
  doc.deleteIn(path);
  return doc.toString(print);
}
