import { isCollection, isScalar, isSeq, parseDocument, YAMLSeq, type Document } from 'yaml';

export type YamlPath = (string | number)[];

/** Writes the file back in its own manner: indentation, lists in line with their name, and the line ends of Windows. */
function print(doc: Document, text: string): string {
  const indent = /^( +)[^\s#-]/m.exec(text)?.[1]!.length ?? 2;
  const written = doc.toString({ lineWidth: 0, flowCollectionPadding: true, indent: Math.min(Math.max(indent, 2), 8), indentSeq: !/^( *)[^\s#-][^\n]*:[ \t]*\r?\n\1- /m.test(text) });
  return text.includes('\r\n') ? written.replace(/\r?\n/g, '\r\n') : written;
}

/** Sets one value and leaves comments, order and unknown sections as they are. */
export function setIn(text: string, path: YamlPath, value: unknown): string {
  const doc = parseDocument(text);
  // An empty section, "repos:" with nothing below it, is null and cannot hold a key.
  for (let i = 1; i < path.length; i++) {
    const above = path.slice(0, i);
    if (doc.hasIn(above) && !isCollection(doc.getIn(above, true))) doc.setIn(above, doc.createNode({}));
  }
  doc.setIn(path, doc.createNode(value));
  return print(doc, text);
}

/** Adds an item to the end of a list. Comments of an empty list stay. */
export function appendTo(text: string, section: string, item: object): string {
  const doc = parseDocument(text);
  let list = doc.getIn([section], true);
  if (!isSeq(list)) {
    const made = new YAMLSeq();
    if (isScalar(list)) made.commentBefore = [list.commentBefore, list.comment].filter(Boolean).join('\n') || null;
    doc.setIn([section], made);
    list = made;
  }
  const items = list as YAMLSeq;
  if (items.items.length === 0) items.flow = false;
  items.add(doc.createNode(item));
  return print(doc, text);
}

export function removeIn(text: string, path: YamlPath): string {
  const doc = parseDocument(text);
  if (!doc.hasIn(path)) return text;
  doc.deleteIn(path);
  return print(doc, text);
}
